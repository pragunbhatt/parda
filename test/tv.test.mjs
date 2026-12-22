import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { boot } from './helper.mjs';

let S, u;

before(
  async () => {
    S = await boot(18887, 'Road Film (2025).mkv', 26);
    fs.writeFileSync(path.join(S.dir, 'Road Film (2025).hi.srt'), '1\n00:00:01,000 --> 00:00:02,000\nनमस्ते\n');
    u = (p) => `${S.base}${p}?key=${S.key}`;
  },
  { timeout: 300000 },
);

after(() => S.stop());

const probe = (f, args) => execFileSync('ffprobe', ['-v', 'error', ...args, '-of', 'csv=p=0', f], { encoding: 'utf8' })
  .trim()
  .split('\n')
  .map((l) => l.replace(/,$/, ''));

test('library lists chapters, qualities, frame rate and side subtitles', async () => {
  const [m] = (await (await fetch(u('/library'))).json()).movies;
  assert.deepEqual(m.qualities, ['1080p', '720p', '480p']);
  assert.deepEqual(m.chapters.map((c) => c.title), ['Opening', 'The road']);
  assert.equal(m.video.fps, 23.976);
  assert.equal(m.sideSubs[0].language, 'hi');
  assert.equal(m.path, undefined);
  assert.match(await (await fetch(u(`/subs/${S.id}/side/0`))).text(), /नमस्ते/);
});

test('previews and text subtitles are prepared in the background', async () => {
  let m;
  for (let i = 0; i < 100; i++) {
    [m] = (await S.json('/control/status')).movies;
    if (m.thumbs && m.subsReady) break;
    await new Promise((r) => setTimeout(r, 200));
  }
  assert.ok(m.thumbs, 'thumbnails');
  assert.equal((await fetch(u(`/image/${S.id}/thumbs-0`))).status, 200);
  const sub = m.subtitles[0].index;
  assert.match(await (await fetch(u(`/subs/${S.id}/${sub}`))).text(), /00:09\.000 --> 00:11\.000\s+Again/);
});

test('lower quality: jumping straight to the middle lands on the right time, then plays on without gaps', async () => {
  const audio = 2, get = async (n) => {
    const r = await fetch(u(`/convert/${S.id}/1080p/${audio}/${n}.ts`));
    assert.equal(r.status, 200, `piece ${n}`);
    const f = path.join(S.dir, `p${n}.ts`);
    fs.writeFileSync(f, Buffer.from(await r.arrayBuffer()));
    return f;
  };
  const t0 = Date.now();
  const f3 = await get(3);
  console.log('first piece after a jump:', Date.now() - t0, 'ms');
  const pts = (f) =>
    probe(f, ['-select_streams', 'v', '-show_entries', 'packet=pts_time']).map(Number).sort((a, b) => a - b);
  const a = pts(f3), b = pts(await get(4)), c = pts(await get(0)), d = pts(await get(1));
  assert.ok(Math.abs(a[0] - 12) < 0.06, `piece 3 starts at ${a[0]}`);
  assert.ok(Math.abs(b[0] - a.at(-1) - 1 / 23.976) < 0.01, 'no gap 3-4');
  assert.ok(Math.abs(c[0]) < 0.12, `piece 0 starts at ${c[0]}`);
  assert.ok(Math.abs(d[0] - c.at(-1) - 1 / 23.976) < 0.01, 'no gap 0-1');
  assert.equal(probe(f3, ['-select_streams', 'v', '-show_entries', 'stream=width,height'])[0], '1920,1080');
});

test('every piece in the playlist can be played, start to end', () => {
  const out = execFileSync(
    'ffprobe',
    [
      '-v', 'error', '-count_packets', '-select_streams', 'v', '-show_entries', 'stream=nb_read_packets',
      '-of', 'csv=p=0', u(`/convert/${S.id}/720p/1/index.m3u8`),
    ],
    { encoding: 'utf8' },
  );
  assert.ok(Math.abs(Number(out.trim().split(/\s+/)[0]) - 26 * 23.976) <= 3, out);
});

test('a TV joins only after someone at the Mac says yes, and can be removed', async () => {
  const ask = () =>
    S.json('/join', { method: 'POST', headers: {}, body: JSON.stringify({ name: 'Living Room TV <b>' }) });
  const say = (id, allow) => S.json('/control/answer', { method: 'POST', body: JSON.stringify({ id, allow }) });
  const j = await ask();
  assert.match(j.code, /^\d{4}$/);
  assert.equal((await S.json(`/join/${j.id}`)).answer, 'waiting');
  assert.deepEqual((await S.json('/control/status')).asks, [{ id: j.id, name: 'Living Room TV b', code: j.code }]);
  await say(j.id, true);
  const { key } = await S.json(`/join/${j.id}`);
  const lib = () => fetch(`${S.base}/library?key=${key}`).then((r) => r.status);
  assert.equal(await lib(), 200);
  assert.equal((await S.json(`/join/${j.id}`)).key, undefined);
  await S.json(`/control/devices/${j.id}`, { method: 'DELETE' });
  assert.equal(await lib(), 401);
  const n = await ask();
  await say(n.id, false);
  assert.deepEqual(await S.json(`/join/${n.id}`), { answer: 'no' });
  for (let i = 0; i < 4; i++) await ask();
  assert.equal((await fetch(S.base + '/join', { method: 'POST', body: '{}' })).status, 429);
});
