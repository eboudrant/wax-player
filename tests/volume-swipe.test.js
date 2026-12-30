// How far a finger moves the volume (static/js/volume-swipe.js): run with `node --test tests/volume-swipe.test.js` (CI: JavaScript job).
const test = require('node:test');
const assert = require('node:assert/strict');
const { TOUCH_VOLUME, VolumeSwipe: V } = require('../static/js/volume-swipe.js');
const { width, swipes } = require('../shared/cases/volume-swipe.json');

/** The finger's places [ms, x, y] -> every volume that is given, and the one at the end. */
function swipe(level, max, moves, lifted = moves.at(-1)[0]) {
  const s = V.start(0, 0, 0, level, { min: 0, max, width });
  const gives = moves.flatMap(([at, x, y]) => (V.moves(s, x, y, at) ? [V.to(s, x, y, at)] : []));
  return { gives, is: s.moved ? V.lift(s, lifted) : null };
}

/** What it was before: right and up alike, by the distance and the speed. */
function before(level, max, moves) {
  let [x, y, at, value, speed, moved] = [0, 0, 0, level, 0, false];
  for (const [t, nx, ny] of moves) {
    if (!moved && Math.hypot(nx, ny) < 6) continue;
    moved = true;
    const [dx, dy, dt] = [nx - x, ny - y, Math.max(1, t - at)];
    speed = speed * 0.6 + (Math.hypot(dx, dy) / dt) * 0.4;
    value = Math.min(max, Math.max(0, value + (dx - dy) * (max / width) * Math.min(1.5, Math.max(0.25, speed / 0.8))));
    [x, y, at] = [nx, ny, t];
  }
  return Math.round(value);
}

const straight = (dx, dy, ms, every = 16, from = 0) => {
  const n = Math.max(1, Math.round(ms / every));
  return Array.from({ length: n }, (_, i) => [from + (ms * (i + 1)) / n, (dx * (i + 1)) / n, (dy * (i + 1)) / n]);
};

test('the shared cases (shared/cases/volume-swipe.json)', () => {
  for (const c of swipes) assert.deepEqual(swipe(c.level, c.max, c.moves, c.lifted), { gives: c.gives, is: c.is }, c.name);
});

test('up or down: never more than one step from where it was in the first 250 ms, however it goes', () => {
  for (const max of [100, 60, 40, 12]) {
    const step = Math.max(1, Math.round(max * 0.05));
    for (const level of [0, 3, Math.round(max / 2), max]) {
      for (const far of [-2000, -200, -41, 41, 200, 2000]) for (const ms of [1, 16, 60, 100, 249]) for (const every of [1, 8, 16, 50]) for (const rests of [0, 40, 3000]) {
        const { gives, is } = swipe(level, max, straight(far / 10, far, ms, every, rests));
        for (const v of [...gives, is]) assert.ok(Math.abs(v - level) <= step && v >= 0 && v <= max, `${far} in ${ms} ms, ${max}: ${level} -> ${v}`);
        if (Math.abs(far) / ms >= 0.6 && ms < 190) assert.equal(is, Math.min(max, Math.max(0, level - Math.sign(far) * step)), `${far} in ${ms} ms every ${every} after ${rests}, ${max}: exactly a step from ${level}`);
      }
    }
  }
});

test('up and down again and again within the start stays within a step', () => {
  for (const v of swipe(50, 100, [[16, 0, -90], [32, 0, 0], [48, 0, 90], [64, 0, 0], [80, 0, -90], [96, 0, 5]]).gives) assert.ok(v >= 45 && v <= 55, `${v}`);
});

test('each flick is one step more', () => {
  let level = 30;
  for (let i = 0; i < 4; i++) level = swipe(level, 100, straight(0, -200, 60)).is;
  assert.equal(level, 50);
});

test('sideways is as it was', () => {
  for (const far of [-200, -30, 30, 200]) for (const ms of [16, 100, 249, 900]) for (const aside of [0, 10, -10]) {
    const moves = straight(far, aside, ms);
    assert.equal(swipe(50, 100, moves).is, before(50, 100, moves), `${far} in ${ms} ms, ${aside} aside`);
  }
});

test('still down after the start: as it was from there on, less what was held back', () => {
  const moves = straight(0, -240, 1600, 10);
  const { gives, is } = swipe(20, 100, moves);
  const at250 = gives[moves.filter(m => m[0] <= 250).length - 1];
  assert.ok(at250 <= 25);
  assert.ok(is > at250 + 5 && is <= before(20, 100, moves), `${at250}, then ${is}`);
});

test('turned down on the device meanwhile: a step from there', () => {
  const s = V.start(0, 0, 0, 60, { min: 0, max: 100, width });
  V.moves(s, 0, -50, 16);
  assert.equal(V.to(s, 0, -50, 16), 65);
  V.heard(s, 10);
  assert.ok(V.to(s, 0, -150, 32) <= 15);
  assert.ok(V.lift(s, 40) <= 15);
});

test('while the volume is not known nothing of the way counts', () => {
  const s = V.start(0, 0, 0, 30, { min: 0, max: 100, width });
  V.moves(s, 0, -90, 16);
  V.skip(s, 0, -90, 16);
  assert.ok(V.to(s, 0, -92, 300) <= 32);
});

test('the numbers', () => assert.deepEqual([TOUCH_VOLUME.held, TOUCH_VOLUME.flick, TOUCH_VOLUME.step, TOUCH_VOLUME.still], [250, 0.5, 0.05, 6]));
