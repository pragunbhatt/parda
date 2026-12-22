import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { boot, ctl } from './helper.mjs';

let S, a, b, c;

const post = async (p, body) => {
  const r = await fetch(`${S.base}/control/${p}`, { method: 'POST', headers: ctl, body: JSON.stringify(body) });
  return { code: r.status, ...(await r.json()) };
};

const add = async (name, group) => {
  const f = path.join(S.dir, name);
  fs.copyFileSync(S.clip, f);
  return (await post('movies', { paths: [f], group })).added[0];
};

const groups = async () => (await (await fetch(`${S.base}/library?key=${S.key}`)).json()).groups; // what a TV sees
const one = async (id) => (await groups()).find((g) => g.id === id);

before(
  async () => {
    S = await boot(18987, 'First Film (2024).mkv', 2);
    a = S.id;
    b = await add('Second Film (2025).mkv');
    c = await add('Third Film (2026).mkv');
  },
  { timeout: 300000 },
);

after(() => S.stop());

test('a library starts without groups', async () => assert.deepEqual(await groups(), []));

test('makes a group, and the TV sees it in the same order', async () => {
  const g = await post('groups', { name: '  Comedy\n nights ', add: [c, a, 'nonsense', a] });
  assert.equal(g.code, 200);
  assert.deepEqual(await groups(), [{ id: g.id, name: 'Comedy nights', movies: [c, a] }]);
});

test('names: empty and repeated ones are refused, Hindi and long ones are fine', async () => {
  assert.equal((await post('groups', { name: '   ' })).code, 400);
  assert.equal((await post('groups', {})).code, 400);
  const twice = await post('groups', { name: 'COMEDY nights' });
  assert.equal(twice.code, 409);
  assert.match(twice.error, /already have a group/);
  const h = await post('groups', { name: 'मज़ेदार फ़िल्में' });
  assert.equal((await one(h.id)).name, 'मज़ेदार फ़िल्में'.normalize('NFC'));
  const l = await post('groups', { name: '🎬'.repeat(60) });
  assert.equal((await one(l.id)).name, '🎬'.repeat(40));
  const k = await post('groups', { name: 'कि'.repeat(60) });
  assert.equal((await one(k.id)).name, 'कि'.repeat(40), 'a Hindi letter with its vowel sign counts as one');
  for (const x of [h, l, k]) {
    assert.equal((await fetch(`${S.base}/control/groups/${x.id}`, { method: 'DELETE', headers: ctl })).status, 200);
  }
  assert.equal((await groups()).length, 1);
});

test('a movie can be in two groups; adding, removing, renaming and sorting', async () => {
  const [first] = await groups();
  const g = await post('groups', { name: 'Family', add: [a] });
  assert.equal((await post(`groups/${g.id}`, { add: [b, c] })).code, 200);
  assert.deepEqual((await one(g.id)).movies, [a, b, c]);
  assert.deepEqual((await one(first.id)).movies, [c, a]);
  await post(`groups/${g.id}`, { remove: [b] });
  assert.deepEqual((await one(g.id)).movies, [a, c]);
  await post(`groups/${g.id}`, { order: [c] });
  assert.deepEqual((await one(g.id)).movies, [c, a], 'a movie the Mac did not mention stays');
  await post(`groups/${g.id}`, { name: 'family' });
  assert.equal((await one(g.id)).name, 'family');
  await post(`groups/${g.id}`, { at: 0 });
  assert.deepEqual((await groups()).map((x) => x.name), ['family', 'Comedy nights']);
  await post(`groups/${g.id}`, { at: 99 });
  assert.deepEqual((await groups()).map((x) => x.name), ['Comedy nights', 'family']);
  assert.equal((await post('groups/none', { name: 'x' })).code, 404);
});

test('files can go straight into a group, even ones Parda already has', async () => {
  const g = await post('groups', { name: 'New' });
  const d = await add('Fourth Film (2020).mkv', g.id);
  assert.deepEqual((await one(g.id)).movies, [d]);
  const again = await post('movies', { paths: [path.join(S.dir, 'Second Film (2025).mkv')], group: g.id });
  assert.deepEqual(again.added, []);
  assert.deepEqual((await one(g.id)).movies, [d, b]);
});

test('removing a movie takes it out of every group; deleting a group keeps its movies', async () => {
  await fetch(`${S.base}/control/movies/${c}`, { method: 'DELETE', headers: ctl });
  assert.ok((await groups()).every((g) => !g.movies.includes(c)));
  const before = (await S.json('/control/status')).movies.length;
  const g = (await groups()).at(-1);
  await fetch(`${S.base}/control/groups/${g.id}`, { method: 'DELETE', headers: ctl });
  assert.equal(await one(g.id), undefined);
  assert.equal((await S.json('/control/status')).movies.length, before);
});

test('groups are saved on disk, and only the Mac app can change them', async () => {
  assert
    .deepEqual(JSON.parse(fs.readFileSync(path.join(S.dir, 'data', 'library.json'), 'utf8')).groups, await groups());
  assert.equal(
    (await fetch(`${S.base}/control/groups?key=${S.key}`, { method: 'POST', body: '{"name":"Hacked"}' })).status, 403
  );
  assert.equal((await fetch(`${S.base}/library`)).status, 401);
  assert.ok((await groups()).every((g) => g.name !== 'Hacked'));
});
