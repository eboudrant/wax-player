// The speaker of the playing line (static/js/sound-levels.js): how full its waves are. Levels are invented. CI: JavaScript job.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const S = require('../static/js/sound-levels.js');

/** dBFS levels -> the server's bytes (server/meters.py), the same on both sides. */
const bytes = levels => Uint8Array.from(levels.flatMap(db => Array(4).fill(db === -Infinity ? 0 : Math.round((db + 60) * 4))));
const beat = (loud, quiet) => Array.from({ length: 1200 }, (_, i) => (i % 10 < 3 ? loud : quiet));

test('the loud passages light all three waves, the quiet ones none, in a loud record as in a quiet one, and in a quiet part of a loud one', () => {
  for (const [loud, quiet] of [[-8, -18], [-32, -42]]) {
    const full = S.fullness(bytes(beat(loud, quiet)));
    assert.deepEqual([full.length, full[0], full[5]], [1200, 1, 0]);
  }
  const both = S.fullness(bytes([...beat(-8, -18), ...beat(-32, -42)]));
  assert.deepEqual([both[600], both[605], both[1800], both[1805]], [1, 0, 1, 0]);
});

test('music that hardly changes is not pulled apart, silence and an empty track are nothing', () => {
  const even = S.fullness(bytes(beat(-10, -11)));
  assert.ok(even[5] > 0.8, 'one dB is little');
  assert.deepEqual([...S.fullness(bytes([-Infinity, -Infinity]))], [0, 0]);
  assert.equal(S.fullness(bytes([])).length, 0);
  const gap = S.fullness(bytes([...beat(-10, -20), -Infinity]));
  assert.equal(gap[1200], 0);
});

test('the inner wave comes first, each from faint to full', () => {
  assert.deepEqual(S.waves(0), [0.16, 0.16, 0.16]);
  assert.deepEqual(S.waves(1), [1, 1, 1]);
  const [a, b, c] = S.waves(0.44);
  assert.deepEqual([a, Math.round(b * 100), c], [1, 58, 0.16]);
  assert.deepEqual(S.waves(0.79), [1, 1, 1], 'all three a little before the loudest');
});

test('up fast, down slower, and as far in many small steps as in one', () => {
  assert.ok(S.follow(0, 1, 0.1) > 0.85);
  assert.ok(S.follow(1, 0, 0.1) > 0.45);
  let x = 0;
  for (let i = 0; i < 10; i++) x = S.follow(x, 1, 0.01);
  assert.ok(Math.abs(x - S.follow(0, 1, 0.1)) < 1e-9);
});

test('the case that every client follows: shared/cases/playing-icon.json', () => {
  const near = (a, b, what) => assert.ok(a.length === b.length && a.every((v, i) => Math.abs(v - b[i]) < 0.0006), `${what}: ${a} is not ${b}`);
  const { tracks, waves, follow } = require('../shared/cases/playing-icon.json');
  for (const { what, rate, frames, full } of tracks) near([...S.fullness(Uint8Array.from(frames.flatMap(([l, r]) => [l, r, 255, 255])), rate)], full, what);
  for (const { full, are } of waves) near(S.waves(full), are, `full ${full}`);
  for (const { from, to, ms, is } of follow) near([S.follow(from, to, ms / 1000)], [is], `${from} to ${to} in ${ms} ms`);
});

/** SoundLevels with a pretend server: `answer(url)` gives each answer. */
function store(answer) {
  const asked = [];
  const box = vm.createContext({ atob, Uint8Array, Float32Array, Math, Map, setTimeout: done => setImmediate(done), MeterScale: { levels: () => [] },
    fetch: async url => { asked.push(url); return answer(url); } });
  vm.runInContext(`${fs.readFileSync(path.join(__dirname, '../static/js/sound-levels.js'), 'utf8')}; this.it = SoundLevels;`, box);
  return { it: box.it, asked };
}
const good = { ok: true, status: 200, json: async () => ({ rate: 20, levels: Buffer.from(bytes(beat(-8, -18))).toString('base64') }) };

test('one answer for a track, however often it is wanted; none is remembered, a server that is busy is asked again', async () => {
  const one = store(async () => good);
  await Promise.all([one.it.want(1), one.it.want(1)]);
  await one.it.want(1);
  assert.equal(one.asked.length, 1);
  assert.deepEqual([one.it.full(1, 0), one.it.full(2, 0)], [1, null], 'of this track only');
  const none = store(async () => ({ ok: false, status: 404 }));
  await none.it.want(1);
  await none.it.want(1);
  assert.deepEqual([none.asked.length, none.it.full(1, 0)], [1, null]);
  const busy = store(async () => ({ ok: false, status: 503 }));
  await busy.it.want(1);
  await busy.it.want(1);
  assert.equal(busy.asked.length, 2);
});

test('an answer that comes late is not taken: another track plays, or nothing with levels', async () => {
  const doors = {};
  const s = store(url => new Promise(done => { doors[url] = () => done(good); }));
  const first = s.it.want(1), second = s.it.want(2);
  doors['/api/tracks/2/meters']();
  await second;
  doors['/api/tracks/1/meters']();
  await first;
  assert.deepEqual([s.it.full(1, 0), s.it.full(2, 0)], [null, 1]);
  const third = s.it.want(3);
  s.it.forget();
  doors['/api/tracks/3/meters']();
  await third;
  assert.equal(s.it.full(3, 0), null);
});
