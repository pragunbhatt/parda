// Lower qualities, made while you watch. The movie is cut into 4-second pieces; ffmpeg
// converts a little ahead of the viewer, pauses when far enough ahead, and restarts on a jump.
import fs from 'node:fs';
import path from 'node:path';
import { spawn } from 'node:child_process';

export const PIECE = 4;

export const QUALITIES = {
  '1080p': { h: 1080, w: 1920, rate: 10000 },
  '720p': { h: 720, w: 1280, rate: 5000 },
  '480p': { h: 480, w: 854, rate: 2000 },
};

const AHEAD_STOP = 15, AHEAD_GO = 8, KEEP_BEHIND = 8, WAIT_FOR = 6, IDLE_MS = 90000;

export const offered = (video) =>
  Object.entries(QUALITIES).filter(([, q]) => q.h < video.height - 8 && q.w < video.width - 8).map(([n]) => n);

export function playlist(duration, suffix = '') {
  const n = Math.max(1, Math.ceil(duration / PIECE - 0.01));
  const out = [
    '#EXTM3U',
    '#EXT-X-VERSION:3',
    '#EXT-X-PLAYLIST-TYPE:VOD',
    `#EXT-X-TARGETDURATION:${PIECE + 1}`,
    '#EXT-X-MEDIA-SEQUENCE:0',
  ];
  for (let i = 0; i < n; i++) {
    out.push(`#EXTINF:${Math.min(PIECE, Math.max(0.1, duration - i * PIECE)).toFixed(3)},`, `${i}.ts${suffix}`);
  }
  return { text: [...out, '#EXT-X-ENDLIST', ''].join('\n'), count: n };
}

export class Converter {
  constructor({ dir, ffmpeg, log }) {
    Object.assign(this, { dir, ffmpeg, log, sessions: new Map() });
    fs.rmSync(dir, { recursive: true, force: true }); // only temporary pieces from last time
    fs.mkdirSync(dir, { recursive: true });
    this.timer = setInterval(
      () => { for (const [k, s] of this.sessions) if (Date.now() - s.used > IDLE_MS) this.drop(k); }, 10000
    );
    this.timer.unref();
  }

  args(movie, quality, audio, first) {
    const q = QUALITIES[quality], at = first * PIECE, mac = process.platform === 'darwin';
    const fit = `scale=w=${q.w}:h=${q.h}:force_original_aspect_ratio=decrease:force_divisible_by=2`;
    // HDR has to be converted to normal colour or it looks grey on a normal picture.
    const hdr = movie.video.hdr && mac;
    const h = 2 * Math.round((q.w * movie.video.height) / movie.video.width / 2);
    const colour = 'color_matrix=bt709:color_primaries=bt709:color_transfer=bt709';
    const vf = hdr
      ? `scale_vt=w=${q.w}:h=${h}:${colour},hwdownload,format=p010le,format=yuv420p`
      : `${fit},format=yuv420p`;
    return [
      '-v', 'error', '-nostdin',
      ...(mac ? ['-hwaccel', 'videotoolbox', ...(hdr ? ['-hwaccel_output_format', 'videotoolbox_vld'] : [])] : []),
      '-ss', String(at), '-i', movie.path, '-map', '0:v:0', ...(audio == null ? [] : ['-map', `0:${audio}`]),
      '-sn', '-dn', '-map_chapters', '-1',
      '-vf', vf, '-c:v', mac ? 'h264_videotoolbox' : 'libx264',
      ...(mac ? ['-allow_sw', '1'] : ['-preset', 'veryfast']), '-profile:v', 'high',
      '-b:v', `${q.rate}k`, '-maxrate', `${Math.round(q.rate * 1.4)}k`, '-bufsize', `${q.rate * 2}k`,
      '-force_key_frames', `expr:gte(t,n_forced*${PIECE})`, '-c:a', 'aac', '-ac', '2', '-ar', '48000',
      '-b:a', '192k',
      '-output_ts_offset', String(at), '-muxdelay', '0', '-muxpreload', '0', '-max_muxing_queue_size', '2048',
      '-f', 'hls', '-hls_time', String(PIECE), '-hls_list_size', '0', '-hls_segment_type', 'mpegts',
      '-hls_flags', 'temp_file',
      '-start_number', String(first), '-hls_segment_filename', '%d.ts', 'list.m3u8',
    ];
  }

  start(s, first) {
    this.kill(s);
    s.first = first;
    s.made = first - 1;
    s.failed = false;
    s.paused = false;
    const p = spawn(
      this.ffmpeg, this.args(s.movie, s.quality, s.audio, first), { cwd: s.dir, stdio: ['ignore', 'ignore', 'pipe'] }
    );
    s.proc = p;
    let err = '';
    p.stderr.on('data', (d) => { err = (err + d).slice(-2000); });
    const done = (code) => {
      if (s.proc !== p) return;
      s.proc = null;
      s.ended = code === 0;
      s.failed = code !== 0;
      if (s.failed) this.log('convert failed', s.movie.title, err.trim());
    };
    p.on('exit', done);
    p.on('error', () => done(1));
    s.ended = false;
  }

  kill(s) {
    const p = s.proc;
    s.proc = null;
    if (p) p.kill('SIGKILL');
  }

  drop(key) {
    const s = this.sessions.get(key);
    if (!s) return;
    this.sessions.delete(key);
    this.kill(s);
    fs.rm(s.dir, { recursive: true, force: true }, () => {});
  }

  close() {
    clearInterval(this.timer);
    for (const k of [...this.sessions.keys()]) this.drop(k);
  }

  pace(s, n) {
    while (fs.existsSync(path.join(s.dir, `${s.made + 1}.ts`))) s.made++;
    if (s.proc && process.platform !== 'win32') {
      if (!s.paused && s.made > s.want + AHEAD_STOP) {
        s.proc.kill('SIGSTOP');
        s.paused = true;
      } else if (s.paused && s.made < s.want + AHEAD_GO) {
        s.proc.kill('SIGCONT');
        s.paused = false;
      }
    }
  }

  /** Returns the finished file for piece n, or null if it could not be made. */
  async piece(device, movie, quality, audio, n) {
    const key = [device, movie.id].join('|');
    let s = this.sessions.get(key);
    if (s && (s.quality !== quality || s.audio !== audio)) {
      this.drop(key);
      s = null;
    }
    if (!s) {
      s = { movie, quality, audio, want: n, used: Date.now(), dir: fs.mkdtempSync(path.join(this.dir, 's-')) };
      s.pacer =
        setInterval(() => { if (this.sessions.get(key) !== s) clearInterval(s.pacer); else this.pace(s); }, 500);
      s.pacer.unref();
      this.sessions.set(key, s);
    }
    s.want = n;
    s.used = Date.now();
    const file = path.join(s.dir, `${n}.ts`);
    this.pace(s);
    if (!fs.existsSync(file) && !(s.proc && n >= s.first && n <= s.made + WAIT_FOR)) this.start(s, n);
    for (const f of fs.readdirSync(s.dir)) {
      const i = parseInt(f);
      if (f.endsWith('.ts') && i < n - KEEP_BEHIND) fs.rmSync(path.join(s.dir, f), { force: true });
    }
    for (let i = 0; i < 400; i++) {
      if (fs.existsSync(file)) {
        s.used = Date.now();
        return file;
      }
      // viewer moved on
      if (this.sessions.get(key) !== s || s.want !== n && !(n >= s.first && n <= s.made + WAIT_FOR + 2)) return null;
      if (!s.proc) return fs.existsSync(file) ? file : null;
      this.pace(s);
      await new Promise((r) => setTimeout(r, 50));
    }
    return null;
  }
}
