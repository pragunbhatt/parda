// Things prepared once per movie, in the background: the big picture, preview thumbnails
// for the seek bar, and text subtitles (needed when watching in a lower quality).
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { spawn } from 'node:child_process';

export const THUMB = { every: 10, width: 320, columns: 10, rows: 10 };
export const TEXT_SUBS = new Set(['subrip', 'ass', 'ssa', 'webvtt', 'mov_text', 'text']);

export class Extras {
  constructor({ dir, ffmpeg, log, busy }) {
    Object.assign(this, { dir, ffmpeg, log, busy, queue: [], current: null });
    fs.mkdirSync(dir, { recursive: true });
  }

  folder(id) { return path.join(this.dir, id); }

  run(args, { low, timeout = 60000 } = {}) {
    return new Promise((ok, no) => {
      const p = spawn(this.ffmpeg, ['-nostdin', '-hide_banner', ...args], { stdio: ['ignore', 'ignore', 'pipe'] });
      if (low) {
        this.current = p;
        try { os.setPriority(p.pid, 15); } catch {}
      }
      let err = '';
      const t = setTimeout(() => p.kill('SIGKILL'), timeout);
      p.stderr.on('data', (d) => { err = (err + d).slice(-20000); });
      p.on('error', no);
      p.on('exit', (c) => {
        clearTimeout(t);
        if (low) this.current = null;
        c === 0 ? ok(err) : no(new Error(err.trim().split('\n').pop() || `ffmpeg stopped (${c})`));
      });
    });
  }

  /** Takes stills at a few points, trims black bars, and keeps the most detailed one. */
  async pictures(m, points = [0.08, 0.2, 0.34, 0.5]) {
    const dir = this.folder(m.id);
    fs.mkdirSync(dir, { recursive: true });
    const tries = await Promise.all(
      points.map(async (f, i) => {
        const at = String(m.duration * f), out = path.join(dir, `try${i}.jpg`);
        try {
          const e = await this.run([
            '-v', 'info', '-ss', at, '-i', m.path, '-map', '0:v:0', '-frames:v', '3',
            '-vf', 'cropdetect=limit=0.1:round=2:reset=0:skip=0', '-f', 'null', '-',
          ]);
          const c = [...e.matchAll(/crop=(\d+):(\d+):(\d+):(\d+)/g)].pop();
          const ok = c && c[1] > m.video.width * 0.7 && c[2] > m.video.height * 0.6;
          await this.run([
            '-v', 'error', '-ss', at, '-i', m.path, '-map', '0:v:0', '-frames:v', '1',
            '-vf', `${ok ? c[0] + ',' : ''}scale=1920:-2`, '-q:v', '3', '-y', out,
          ]);
          return { out, size: fs.statSync(out).size };
        } catch {
          return null;
        }
      })
    );
    const best = tries.filter(Boolean).sort((a, b) => b.size - a.size)[0];
    if (best) {
      fs.copyFileSync(best.out, path.join(dir, 'backdrop.jpg'));
      await this.run([
        '-v', 'error', '-i', best.out, '-vf', 'scale=640:360:force_original_aspect_ratio=increase,crop=640:360',
        '-q:v', '3', '-y', path.join(dir, 'card.jpg'),
      ]);
    }
    for (const t of tries) if (t) fs.rmSync(t.out, { force: true });
  }

  later(m, saved) {
    if (!this.queue.some((q) => q.m.id === m.id)) this.queue.push({ m, saved });
    this.pump();
  }

  cancel(id) {
    this.queue = this.queue.filter((q) => q.m.id !== id);
    fs.rmSync(this.folder(id), { recursive: true, force: true });
  }

  close() {
    this.queue = [];
    this.current?.kill('SIGKILL');
  }

  async pump() {
    if (this.running) return;
    this.running = true;
    while (this.queue.length) {
      while (this.busy()) await new Promise((r) => setTimeout(r, 5000).unref()); // converting for a viewer comes first
      const job = this.queue.shift();
      if (!job) break;
      const { m, saved } = job, dir = this.folder(m.id);
      try {
        const subs = m.subtitles.filter((s) => TEXT_SUBS.has(s.codec));
        if (!m.subsReady) {
          if (subs.length) {
            await this.run(
              ['-v', 'error', '-i', m.path, ...subs.flatMap(
                (s) => ['-map', `0:${s.index}`, '-c:s', 'webvtt', '-y', path.join(dir, `sub-${s.index}.vtt`)]
              )],
              { low: true, timeout: 1.2e6 },
            );
          }
          m.subsReady = true;
          saved();
        }
        if (!m.thumbs) {
          const { every, width, columns, rows } = THUMB;
          const h = 2 * Math.round((width * m.video.height) / m.video.width / 2);
          await this.run(
            [
              '-v', 'error', '-skip_frame', 'nokey',
              ...(process.platform === 'darwin' ? ['-hwaccel', 'videotoolbox'] : []), '-i', m.path,
              '-map', '0:v:0', '-an', '-sn',
              '-vf', `fps=1/${every}:start_time=0:round=up,scale=${width}:${h},tile=${columns}x${rows}`,
              '-q:v', '5', '-start_number', '0', '-y', path.join(dir, 'thumbs-%d.jpg'),
            ],
            { low: true, timeout: 3.6e6 },
          );
          m.thumbs = { ...THUMB, height: h };
          saved();
        }
      } catch (e) {
        this.log('extras failed for', m.title, e.message);
      }
    }
    this.running = false;
  }
}
