// Starts a private copy of the server with small generated clips. Never touches the user's movies.
import { spawn, execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

export const ctl = { 'x-parda-control': 'secret' };

export async function boot(port, name, secs) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'parda-')), clip = path.join(dir, name);
  fs.writeFileSync(
    path.join(dir, 's.srt'), '1\n00:00:01,000 --> 00:00:03,000\nHello\n\n2\n00:00:09,000 --> 00:00:11,000\nAgain\n'
  );
  fs.writeFileSync(
    path.join(dir, 'c.txt'),
    [
      ';FFMETADATA1',
      '[CHAPTER]', 'TIMEBASE=1/1', 'START=0', 'END=5', 'title=Opening',
      '[CHAPTER]', 'TIMEBASE=1/1', 'START=5', 'END=10', 'title=The road', '',
    ].join('\n'),
  );
  const make = (video) => execFileSync('ffmpeg', [
    '-y', '-v', 'error', '-f', 'lavfi', '-i', `testsrc2=s=3840x2160:r=24000/1001:d=${secs}`,
    '-f', 'lavfi', '-i', `sine=f=440:d=${secs}`, '-i', path.join(dir, 's.srt'), '-i', path.join(dir, 'c.txt'),
    '-map', '0:v', '-map', '1:a', '-map', '1:a', '-map', '2:s', '-map_metadata', '3',
    ...video, '-b:v', '30M', '-g', '48',
    '-c:a:0', 'eac3', '-c:a:1', 'dca', '-strict', '-2', '-ac', '6', '-c:s', 'srt',
    '-metadata:s:a:0', 'language=hin', '-metadata:s:a:1', 'language=eng',
    '-metadata:s:s:0', 'language=eng', clip,
  ], { stdio: 'pipe' });
  try {
    make(['-c:v', 'hevc_videotoolbox', '-profile:v', 'main10', '-pix_fmt', 'p010le']);
  } catch {
    // Virtual Macs, such as GitHub's, have no video chip. It works without one, only slower.
    make(['-c:v', 'libx265', '-preset', 'ultrafast', '-x265-params', 'log-level=error', '-pix_fmt', 'yuv420p10le']);
  }
  const child = spawn(process.execPath, [fileURLToPath(new URL('../server/server.mjs', import.meta.url))], {
    env: {
      ...process.env,
      PARDA_DATA: path.join(dir, 'data'),
      PARDA_CONTROL: 'secret',
      PARDA_PORT: String(port),
      PARDA_CHILD: '1',
    },
    stdio: ['pipe', 'pipe', 'inherit'],
  });
  const line = await new Promise((r, no) => {
    child.stdout.once('data', (d) => r(String(d)));
    child.once('exit', (c) => no(new Error('server exited ' + c)));
  });
  const base = `http://127.0.0.1:${JSON.parse(line).port}`;
  const json = async (p, o = {}) => (await fetch(base + p, { headers: ctl, ...o })).json();
  const added =
    await json('/control/movies', { method: 'POST', body: JSON.stringify({ paths: [clip, path.join(dir, 's.srt')] }) });
  const key = (await json('/control/status')).key;
  return {
    dir,
    clip,
    child,
    base,
    key,
    json,
    added,
    id: added.added[0],
    stop: async () => {
      child.stdin.end();
      await new Promise((r) => child.once('exit', r));
      fs.rmSync(dir, { recursive: true, force: true });
    },
  };
}
