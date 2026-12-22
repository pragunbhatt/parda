import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import { boot, ctl } from './helper.mjs';

let S, base, key, id, bytes, clip;

before(
  async () => {
    S = await boot(18787, 'Test.Film (2026) {Hindi-English} 2160p [Group].mkv', 10);
    ({ base, key, id, clip } = S);
    bytes = fs.readFileSync(clip);
    assert.equal(S.added.added.length, 1);
    assert.equal(S.added.failed.length, 1);
  },
  { timeout: 300000 },
);

after(() => S.stop());
const get = (r, h = {}) => fetch(`${base}/stream/${id}?key=${key}`, { headers: { ...(r && { range: r }), ...h } });

test('reads title, quality and every track', async () => {
  const [m] = (await (await fetch(`${base}/library?key=${key}`)).json()).movies;
  assert.equal(m.title, 'Test Film');
  assert.equal(m.year, 2026);
  assert.equal(m.video.quality, '4K');
  assert.equal(m.video.bits, 10);
  assert.deepEqual(m.audio.map((a) => [a.codec, a.language]), [['eac3', 'hin'], ['dts', 'eng']]);
  assert.equal(m.subtitles.length, 1);
  assert.equal(m.path, undefined);
  assert.equal((await fetch(`${base}/image/${id}/card?key=${key}`)).status, 200);
});

test('whole file arrives unchanged', async () => {
  const r = await get();
  assert.equal(r.status, 200);
  assert.ok(Buffer.from(await r.arrayBuffer()).equals(bytes));
});

test('seeking: middle, end and impossible ranges', async () => {
  let r = await get('bytes=1000-1999');
  assert.equal(r.status, 206);
  assert.equal(r.headers.get('content-range'), `bytes 1000-1999/${bytes.length}`);
  assert.ok(Buffer.from(await r.arrayBuffer()).equals(bytes.subarray(1000, 2000)));
  r = await get('bytes=-500');
  assert.ok(Buffer.from(await r.arrayBuffer()).equals(bytes.subarray(-500)));
  r = await get(`bytes=${bytes.length}-`);
  assert.equal(r.status, 416);
  r = await get('bytes=0-9', { 'if-range': '"old"' });
  assert.equal(r.status, 200);
  await r.arrayBuffer();
});

test('a real decoder can jump to 8s and switch to the second audio track over the network', () => {
  const out = execFileSync(
    'ffmpeg',
    [
      '-v', 'error', '-ss', '8', '-i', `${base}/stream/${id}?key=${key}`, '-map', '0:v:0', '-map', '0:a:1',
      '-t', '1', '-f', 'framemd5', '-',
    ],
    { encoding: 'utf8' },
  );
  assert.ok(out.split('\n').filter((l) => l.startsWith('0,')).length >= 23);
});

test('strangers on the Wi-Fi are refused', async () => {
  assert.equal((await fetch(`${base}/library`)).status, 401);
  assert.equal((await fetch(`${base}/stream/${id}?key=nope`)).status, 401);
  assert.equal((await fetch(`${base}/control/status`)).status, 403);
  assert.equal((await fetch(`${base}/control/movies/${id}`, { method: 'DELETE' })).status, 403);
  const lan = Object.values(os.networkInterfaces()).flat().find((a) => a.family === 'IPv4' && !a.internal)?.address;
  if (lan) {
    assert.equal((await fetch(`${base.replace('127.0.0.1', lan)}/control/status`, { headers: ctl })).status, 403);
  }
});

test('stopping mid-movie many times leaves the server healthy', async () => {
  await Promise.all(
    Array.from({ length: 30 }, async () => {
      const a = new AbortController();
      const r = await fetch(`${base}/stream/${id}?key=${key}`, { signal: a.signal });
      const rd = r.body.getReader();
      await rd.read();
      a.abort();
      await rd.closed.catch(() => {});
    })
  );
  assert.equal((await fetch(base + '/health')).status, 200);
});

test('removing a movie from the list keeps the file', async () => {
  assert.equal((await fetch(`${base}/control/movies/${id}`, { method: 'DELETE', headers: ctl })).status, 200);
  assert.ok(fs.existsSync(clip));
});
