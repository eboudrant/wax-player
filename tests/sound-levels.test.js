// The speaker of the playing line (static/js/sound-levels.js): how full its waves are. Levels are invented. CI: JavaScript job.
const test = require('node:test');
const assert = require('node:assert/strict');
const S = require('../static/js/sound-levels.js');

/** dBFS levels -> the server's bytes (server/meters.py), the same on both sides. */
const bytes = levels => Uint8Array.from(levels.flatMap(db => Array(4).fill(db === -Infinity ? 0 : Math.round((db + 60) * 4))));
const beat = (loud, quiet) => Array.from({ length: 1200 }, (_, i) => (i % 10 < 3 ? loud : quiet));

test('the loud passages light all three waves, the quiet ones none, in a loud record as in a quiet one', () => {
  for (const [loud, quiet] of [[-8, -18], [-32, -42]]) {
    const full = S.fullness(bytes(beat(loud, quiet)));
    assert.deepEqual([full.length, full[0], full[5]], [1200, 1, 0]);
  }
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
  const [a, b, c] = S.waves(0.5);
  assert.deepEqual([a, Math.round(b * 100), c], [1, 58, 0.16]);
});

test('up fast, down slowly, and as far in many small steps as in one', () => {
  assert.ok(S.follow(0, 1, 0.1) > 0.85);
  assert.ok(S.follow(1, 0, 0.1) > 0.6);
  let x = 0;
  for (let i = 0; i < 10; i++) x = S.follow(x, 1, 0.01);
  assert.ok(Math.abs(x - S.follow(0, 1, 0.1)) < 1e-9);
});

test('the case that every client follows: shared/cases/playing-icon.json', () => {
  const near = (a, b, what) => assert.ok(a.length === b.length && a.every((v, i) => Math.abs(v - b[i]) < 0.0006), `${what}: ${a} is not ${b}`);
  const { tracks, waves, follow } = require('../shared/cases/playing-icon.json');
  for (const { what, frames, full } of tracks) near([...S.fullness(Uint8Array.from(frames.flatMap(([l, r]) => [l, r, 255, 255])))], full, what);
  for (const { full, are } of waves) near(S.waves(full), are, `full ${full}`);
  for (const { from, to, ms, is } of follow) near([S.follow(from, to, ms / 1000)], [is], `${from} to ${to} in ${ms} ms`);
});
