// Parda movie server. No npm packages: only Node's built-in modules plus ffmpeg/ffprobe.
// Movies are never copied or changed. The server remembers where each file is and
// sends the original bytes, so 4K quality is untouched.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import crypto from 'node:crypto';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { pipeline } from 'node:stream';
import { Converter, offered, playlist } from './hls.mjs';
import { Extras, TEXT_SUBS } from './extras.mjs';

const run = promisify(execFile);
const DATA = process.env.PARDA_DATA || path.join(os.homedir(), '.parda');
const CONTROL = process.env.PARDA_CONTROL || crypto.randomBytes(24).toString('hex');
const FIRST_PORT = Number(process.env.PARDA_PORT || 8787);
const FFMPEG = process.env.PARDA_FFMPEG || 'ffmpeg';
const FFPROBE = process.env.PARDA_FFPROBE || 'ffprobe';
const NAME = process.env.PARDA_NAME || os.hostname().replace(/\.local$/, '').replace(/-/g, ' ');
const VIDEO = new Set(['.mkv', '.mp4', '.m4v', '.mov', '.webm', '.ts', '.m2ts', '.avi']);

const MIME = {
  '.mkv': 'video/x-matroska', '.mp4': 'video/mp4', '.m4v': 'video/mp4', '.mov': 'video/quicktime',
  '.webm': 'video/webm', '.ts': 'video/mp2t', '.m2ts': 'video/mp2t', '.avi': 'video/x-msvideo',
};

fs.mkdirSync(DATA, { recursive: true, mode: 0o700 });
const STATE_FILE = path.join(DATA, 'library.json');

function loadState() {
  let raw;
  try {
    raw = fs.readFileSync(STATE_FILE, 'utf8');
  } catch (e) {
    if (e.code === 'ENOENT') return { key: crypto.randomBytes(16).toString('hex'), movies: [] };
    throw e;
  }
  try {
    return JSON.parse(raw);
  } catch {
    // Keep a damaged file for recovery instead of silently overwriting it.
    fs.renameSync(STATE_FILE, `${STATE_FILE}.damaged-${Date.now()}`);
    return { key: crypto.randomBytes(16).toString('hex'), movies: [] };
  }
}

const state = loadState();
state.devices ||= [];
state.groups ||= [];
state.id ||= crypto.randomBytes(6).toString('hex');

function save() {
  const tmp = STATE_FILE + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(state, null, 2), { mode: 0o600 });
  fs.renameSync(tmp, STATE_FILE);
}

save();

export function parseName(file) {
  const base = path.basename(file, path.extname(file));
  const m = base.match(/^(.*?)[\s._([-]+((?:19|20)\d{2})(?=[\s._)\]-]|$)/);
  const clean = (s) => s.replace(/\{.*?\}|\[.*?\]/g, ' ').replace(/[._]+/g, ' ').replace(/\s+/g, ' ').trim();
  return { title: clean(m?.[1] || base) || base, year: m ? Number(m[2]) : null };
}

async function probe(file) {
  const { stdout } = await run(
    FFPROBE, ['-v', 'error', '-show_format', '-show_streams', '-show_chapters', '-of', 'json', file],
    { maxBuffer: 1 << 26, timeout: 60000 },
  );
  const j = JSON.parse(stdout);
  const of = (t) => j.streams.filter((s) => s.codec_type === t && !s.disposition?.attached_pic);
  const v = of('video')[0];
  if (!v) throw new Error('No video found in this file');
  const dovi = v.side_data_list?.some((d) => /DOVI/.test(d.side_data_type || ''));
  const hdr = dovi
    ? 'Dolby Vision'
    : v.color_transfer === 'smpte2084'
    ? 'HDR10'
    : v.color_transfer === 'arib-std-b67'
    ? 'HLG'
    : null;
  const quality = v.width >= 3200 || v.height >= 1800
    ? '4K'
    : v.width >= 1800 || v.height >= 1000
    ? '1080p'
    : v.width >= 1200 || v.height >= 700
    ? '720p'
    : 'SD';
  const track = (s) => ({
    index: s.index,
    codec: s.codec_name,
    language: s.tags?.language || null,
    title: s.tags?.title || null,
    channels: s.channels || undefined,
    profile: s.profile && s.profile !== 'unknown' ? s.profile : undefined,
    forced: !!s.disposition?.forced,
    isDefault: !!s.disposition?.default,
  });
  const [fn, fd] = (v.avg_frame_rate || '0/1').split('/').map(Number);
  return {
    duration: Number(j.format.duration) || 0, bitrate: Number(j.format.bit_rate) || 0,
    video: {
      codec: v.codec_name,
      width: v.width,
      height: v.height,
      quality,
      hdr,
      bits: /10/.test(v.pix_fmt || '') ? 10 : 8,
      fps: fd ? Math.round((fn / fd) * 1000) / 1000 : 0,
    },
    chapters: (j.chapters || []).map((c) => ({ start: Number(c.start_time) || 0, title: c.tags?.title || null })),
    audio: of('audio').map(track), subtitles: of('subtitle').map(track),
  };
}

const converter = new Converter({ dir: path.join(DATA, 'pieces'), ffmpeg: FFMPEG, log });

const extras =
  new Extras({ dir: path.join(DATA, 'extras'), ffmpeg: FFMPEG, log, busy: () => converter.sessions.size > 0 });

const extra = (id, name) => path.join(extras.folder(id), name);

// Subtitle files sitting next to the movie: "Movie.srt", "Movie.en.srt"...
function sideSubs(m) {
  const dir = path.dirname(m.path), base = path.basename(m.path, path.extname(m.path));
  try {
    const files = fs.readdirSync(dir).filter((f) => f.startsWith(base) && /\.(srt|vtt|ass|ssa)$/i.test(f)).sort();
    return files.map((f, n) => ({
      n,
      name: f,
      format: path.extname(f).slice(1).toLowerCase(),
      language: f.slice(base.length).match(/^[._-]([a-z]{2,3})\./i)?.[1]?.toLowerCase() || null,
    }));
  } catch {
    return [];
  }
}

function findVideos(p, depth = 0) {
  const st = fs.statSync(p);
  if (st.isFile()) return VIDEO.has(path.extname(p).toLowerCase()) ? [p] : [];
  if (!st.isDirectory() || depth > 3) return [];
  return fs.readdirSync(p).filter((n) => !n.startsWith('.')).flatMap((n) => {
    try { return findVideos(path.join(p, n), depth + 1); } catch { return []; }
  });
}

// Groups made at the Mac, such as "Comedy". Each one becomes a row on the TV, and a movie can be in several.
const letters = new Intl.Segmenter();

function groupName(s) {
  const clean = String(s ?? '').normalize('NFC').replace(/[\s\p{Cc}]+/gu, ' ').trim();
  // A letter here is what a person sees as one, so a Hindi letter or an emoji is never cut in half.
  return Array.from(letters.segment(clean), (x) => x.segment).slice(0, 40).join('').trim();
}

function changeGroup(id, b) { // no id makes a new group
  const g =
    id ? state.groups.find((x) => x.id === id) : { id: crypto.randomBytes(6).toString('hex'), name: '', movies: [] };
  if (!g) return [404, { error: 'That group is gone' }];
  const name = id && b.name === undefined ? g.name : groupName(b.name);
  const ids = (k) => (Array.isArray(b[k]) ? b[k] : []);
  if (!name) return [400, { error: 'A group needs a name' }];
  if (state.groups.some((x) => x !== g && x.name.toLowerCase() === name.toLowerCase())) {
    return [409, { error: `You already have a group called ${name}` }];
  }
  g.name = name;
  // Only the difference is sent, so a movie that was added meanwhile never drops out.
  const gone = new Set(ids('remove')), real = new Set(state.movies.map((m) => m.id));
  g.movies = [...new Set([...g.movies, ...ids('add')])].filter((m) => real.has(m) && !gone.has(m));
  if (b.order) g.movies = [...new Set([...ids('order').filter((m) => g.movies.includes(m)), ...g.movies])];
  if (!id) state.groups.push(g);
  if (Number.isInteger(b.at)) {
    state.groups.splice(state.groups.indexOf(g), 1);
    state.groups.splice(Math.max(0, b.at), 0, g);
  }
  save();
  return [200, { id: g.id }];
}

async function addPaths(paths, group) {
  const join = (movie) => {
    const g = state.groups.find((x) => x.id === group);
    if (g && !g.movies.includes(movie.id)) {
      g.movies.push(movie.id);
      save();
    }
  };
  const added = [], failed = [];
  const files = [];
  for (const p of paths) {
    try {
      const found = findVideos(path.resolve(p));
      if (!found.length) failed.push({ name: path.basename(p), reason: 'No video files here' });
      files.push(...found);
    } catch (e) {
      failed.push({ name: path.basename(p), reason: e.message });
    }
  }
  for (const file of new Set(files)) {
    const have = state.movies.find((m) => m.path === file);
    if (have) {
      join(have);
      continue;
    }
    try {
      const st = fs.statSync(file);
      const movie = {
        id: crypto.randomBytes(6).toString('hex'),
        path: file,
        ...parseName(file),
        size: st.size,
        addedAt: Date.now(),
        ...(await probe(file))
      };
      const twin = state.movies.find((m) => m.path === file); // added by another request meanwhile
      if (twin) {
        join(twin);
        continue;
      }
      await extras.pictures(movie).catch((e) => log('pictures failed', e.message));
      state.movies.push(movie);
      save();
      join(movie);
      extras.later(movie, save);
      added.push(movie.id);
    } catch (e) {
      failed.push({ name: path.basename(file), reason: 'This file could not be read as a video' });
      log('add failed', file, e.message);
    }
  }
  return { added, failed };
}

const watching = new Map(); // device address -> { id, at }

function watchingNow() {
  const now = Date.now();
  for (const [k, w] of watching) if (now - w.at > 45000) watching.delete(k);
  return [...watching].map(([device, w]) => ({ device, id: w.id }));
}

const publicMovie = (movie) => {
  const { path: p, ...m } = movie;
  return {
    ...m,
    picture: m.pictureTry || 0,
    available: fs.existsSync(p),
    qualities: offered(m.video),
    sideSubs: sideSubs(movie),
    subtitles: m.subtitles.map((s) => ({ ...s, text: TEXT_SUBS.has(s.codec) })),
  };
};

// A new TV asks to join and shows a code; the person at the Mac says yes or no.
const asks = new Map(); // id -> { name, code, at, answer, key }

function liveAsks() {
  for (const [k, a] of asks) if (Date.now() - a.at > 300000) asks.delete(k);
  return asks;
}

const allowed = (key) => same(key, state.key) || state.devices.some((d) => same(key, d.key));

function sendJson(res, code, body) {
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(JSON.stringify(body));
}

const same = (a, b) => {
  const h = (s) => crypto.createHash('sha256').update(String(s ?? '')).digest();
  return crypto.timingSafeEqual(h(a), h(b));
};

// Returns null for "send everything", false for "impossible range", or {start,end}.
export function parseRange(header, size) {
  const m = /^bytes=(\d*)-(\d*)$/.exec(header || '');
  if (!m || (!m[1] && !m[2])) return null;
  let start, end;
  if (!m[1]) {
    const n = Number(m[2]);
    if (!n) return false;
    start = Math.max(0, size - n);
    end = size - 1;
  } else {
    start = Number(m[1]);
    end = m[2] ? Math.min(Number(m[2]), size - 1) : size - 1;
  }
  return start >= size || start > end ? false : { start, end };
}

function stream(req, res, movie) {
  let st;
  try {
    st = fs.statSync(movie.path);
  } catch {
    return sendJson(res, 410, { error: 'This movie file was moved or deleted' });
  }
  const etag = `"${st.size.toString(16)}-${Math.floor(st.mtimeMs).toString(16)}"`;
  const useRange = !req.headers['if-range'] || req.headers['if-range'] === etag;
  const range = useRange ? parseRange(req.headers.range, st.size) : null;
  if (range === false) {
    res.writeHead(416, { 'Content-Range': `bytes */${st.size}` });
    return res.end();
  }
  const { start, end } = range || { start: 0, end: st.size - 1 };
  res.writeHead(range ? 206 : 200, {
    'Content-Type': MIME[path.extname(movie.path).toLowerCase()] || 'application/octet-stream',
    'Content-Length': st.size ? end - start + 1 : 0, 'Accept-Ranges': 'bytes', ETag: etag,
    'Last-Modified': st.mtime.toUTCString(), ...(range && { 'Content-Range': `bytes ${start}-${end}/${st.size}` })
  });
  if (req.method === 'HEAD' || !st.size) return res.end();
  req.socket.setNoDelay(true);
  const who = req.socket.remoteAddress;
  const file = fs.createReadStream(movie.path, { start, end, highWaterMark: 1 << 20 });
  file.on('data', () => watching.set(who, { id: movie.id, at: Date.now() }));
  pipeline(file, res, (e) => {
    if (e && e.code !== 'ERR_STREAM_PREMATURE_CLOSE' && e.code !== 'ECONNRESET' && e.code !== 'EPIPE') {
      log('stream error', e.message);
    }
  });
}

function sendFile(req, res, file, type, age = 0) {
  let st;
  try { st = fs.statSync(file); } catch { return sendJson(res, 404, { error: 'Not found' }); }
  res.writeHead(
    200, { 'Content-Type': type, 'Content-Length': st.size, 'Cache-Control': age ? `max-age=${age}` : 'no-store' }
  );
  if (req.method === 'HEAD') return res.end();
  pipeline(fs.createReadStream(file), res, () => {});
}

async function readBody(req) {
  let s = '';
  for await (const c of req) {
    s += c;
    if (s.length > 1e6) throw new Error('Too large');
  }
  return s ? JSON.parse(s) : {};
}

function lanAddress() {
  const all = Object.entries(os.networkInterfaces()).flatMap(([name, list]) => list.map((a) => ({ name, ...a })));
  const virtual = /^(utun|bridge|vmnet|awdl|llw)/; // VPNs, virtual machines and AirDrop
  const real = all.filter((a) =>
    a.family === 'IPv4' && !a.internal && !a.address.startsWith('169.254.') && !virtual.test(a.name));
  return (real.find((a) => a.name === 'en0') || real[0])?.address || null;
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://x');
    const [, area, id] = url.pathname.split('/');
    const read = req.method === 'GET' || req.method === 'HEAD';

    if (area === 'health') return sendJson(res, 200, { app: 'parda', ok: true, id: state.id, name: NAME });

    if (area === 'control') {
      // Changing the library: only the Mac app itself, from this computer.
      const local = ['127.0.0.1', '::1', '::ffff:127.0.0.1'].includes(req.socket.remoteAddress);
      if (!local || !same(req.headers['x-parda-control'], CONTROL)) return sendJson(res, 403, { error: 'Not allowed' });
      if (req.method === 'POST' && id === 'movies') {
        const b = await readBody(req);
        return sendJson(res, 200, await addPaths(b.paths || [], b.group));
      }
      if (req.method === 'DELETE' && id === 'movies') {
        const mid = url.pathname.split('/')[3];
        const i = state.movies.findIndex((m) => m.id === mid);
        if (i < 0) return sendJson(res, 404, { error: 'Movie not found' });
        state.movies.splice(i, 1);
        for (const g of state.groups) g.movies = g.movies.filter((m) => m !== mid);
        save();
        extras.cancel(mid); // our own pictures and thumbnails; the movie file is left alone
        return sendJson(res, 200, { ok: true });
      }
      if (id === 'groups') {
        const gid = url.pathname.split('/')[3];
        if (req.method === 'POST') return sendJson(res, ...changeGroup(gid, await readBody(req)));
        if (req.method === 'DELETE') {
          // only the group; its movies stay
          state.groups = state.groups.filter((g) => g.id !== gid);
          save();
          return sendJson(res, 200, { ok: true });
        }
      }
      if (read && id === 'status') {
        return sendJson(res, 200, {
          key: state.key, address: lanAddress(), port: server.address().port,
          movies: state.movies.map(publicMovie), groups: state.groups, watching: watchingNow(),
          asks: [...liveAsks()].filter(([, a]) => !a.answer).map(([i, a]) => ({ id: i, name: a.name, code: a.code })),
          devices: state.devices.map((d) => ({ id: d.id, name: d.name })),
        });
      }
      if (req.method === 'POST' && id === 'picture') {
        // try stills from other moments
        const m = state.movies.find((x) => x.id === url.pathname.split('/')[3]);
        if (!m) return sendJson(res, 404, { error: 'Movie not found' });
        m.pictureTry = ((m.pictureTry || 0) + 1) % 12;
        await extras.pictures(m, [((m.pictureTry * 0.0731 + 0.06) % 0.8) + 0.05]);
        save();
        return sendJson(res, 200, { ok: true });
      }
      if (req.method === 'POST' && id === 'answer') {
        const b = await readBody(req), a = liveAsks().get(b.id);
        if (!a || a.answer) return sendJson(res, 404, { error: 'That request has expired' });
        a.answer = b.allow ? 'yes' : 'no';
        if (b.allow) {
          a.key = crypto.randomBytes(16).toString('hex');
          state.devices.push({ id: b.id, name: a.name, key: a.key, at: Date.now() });
          save();
        }
        return sendJson(res, 200, { ok: true });
      }
      if (req.method === 'DELETE' && id === 'devices') {
        const did = url.pathname.split('/')[3];
        state.devices = state.devices.filter((d) => d.id !== did);
        save();
        return sendJson(res, 200, { ok: true });
      }
      return sendJson(res, 404, { error: 'Not found' });
    }

    if (area === 'join') {
      if (req.method === 'POST') {
        if ([...liveAsks().values()].filter((a) => !a.answer).length >= 4) {
          return sendJson(res, 429, { error: 'Too many requests' });
        }
        const said = String((await readBody(req)).name || '').replace(/[^\p{L}\p{N} ._'()-]/gu, '').slice(0, 40);
        const name = said || 'TV';
        const aid = crypto.randomBytes(12).toString('hex'), code = String(crypto.randomInt(1000, 10000));
        asks.set(aid, { name, code, at: Date.now() });
        return sendJson(res, 200, { id: aid, code });
      }
      const a = liveAsks().get(id);
      if (!a) return sendJson(res, 404, { error: 'That request has expired' });
      if (a.answer) asks.delete(id);
      return sendJson(res, 200, { answer: a.answer || 'waiting', key: a.key });
    }

    // Everything else needs this library's key, so others on a shared Wi-Fi can't browse it.
    if (!allowed(url.searchParams.get('key') || req.headers['x-parda-key'])) {
      return sendJson(res, 401, { error: 'Wrong or missing key' });
    }
    if (!read) return sendJson(res, 405, { error: 'Not allowed' });
    if (area === 'library') {
      return sendJson(res, 200, { name: NAME, movies: state.movies.map(publicMovie), groups: state.groups });
    }
    const movie = state.movies.find((m) => m.id === id);
    if (area === 'stream' && movie) return stream(req, res, movie);
    const parts = url.pathname.split('/').slice(3);
    if (movie && area === 'image' && /^(card|backdrop|thumbs-\d+)$/.test(parts[0])) {
      return sendFile(req, res, extra(id, parts[0] + '.jpg'), 'image/jpeg', 86400);
    }
    if (movie && area === 'subs') {
      if (parts[0] === 'side') {
        const s = sideSubs(movie)[Number(parts[1])];
        return s
          ? sendFile(req, res, path.join(path.dirname(movie.path), s.name), 'text/plain; charset=utf-8')
          : sendJson(res, 404, { error: 'Not found' });
      }
      if (/^\d+$/.test(parts[0])) {
        return sendFile(req, res, extra(id, `sub-${parts[0]}.vtt`), 'text/vtt; charset=utf-8');
      }
    }
    if (movie && area === 'convert' && offered(movie.video).includes(parts[0])) {
      // /convert/<movie>/<quality>/<audio track>/<piece>
      const [quality, a, name] = parts;
      const audio = movie.audio.some((t) => String(t.index) === a) ? Number(a) : movie.audio[0]?.index ?? null;
      const { text, count } = playlist(
        movie.duration, url.searchParams.has('key') ? `?key=${encodeURIComponent(url.searchParams.get('key'))}` : ''
      );
      if (name === 'index.m3u8') {
        res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl', 'Cache-Control': 'no-store' });
        return res.end(req.method === 'HEAD' ? '' : text);
      }
      const n = /^(\d+)\.ts$/.exec(name)?.[1];
      if (n && Number(n) < count) {
        const who = req.socket.remoteAddress;
        watching.set(who, { id: movie.id, at: Date.now() });
        const file = await converter.piece(who, movie, quality, audio, Number(n));
        return file ? sendFile(req, res, file, 'video/mp2t') : sendJson(res, 503, { error: 'This part is not ready' });
      }
    }
    sendJson(res, 404, { error: 'Not found' });
  } catch (e) {
    log('request failed', e.message);
    if (!res.headersSent) sendJson(res, 400, { error: 'Bad request' }); else res.destroy();
  }
});

server.requestTimeout = 0; // a movie takes hours; never cut it off
server.keepAliveTimeout = 60000;

function log(...a) { console.error(new Date().toISOString(), ...a); }

let port = FIRST_PORT;

server.on('error', (e) => {
  if (e.code === 'EADDRINUSE' && port < FIRST_PORT + 10) return server.listen(++port, '0.0.0.0');
  log(e.message);
  process.exit(1);
});

server.on('listening', () => console.log(JSON.stringify({ ready: true, port })));
server.listen(port, '0.0.0.0');

// The Mac app holds our stdin open. If the app quits or crashes, we stop too.
if (process.env.PARDA_CHILD) {
  process.stdin.resume();
  process.stdin.on('end', stop);
}

function stop() {
  converter.close();
  extras.close();
  process.exit(0);
}

process.on('SIGTERM', stop);
process.on('SIGINT', stop);

// Finish anything that was interrupted last time.
for (const m of state.movies) if ((!m.subsReady || !m.thumbs) && fs.existsSync(m.path)) extras.later(m, save);
