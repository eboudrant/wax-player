// How far a finger moves the volume (static/js/volume-swipe.js): run with `node --test tests/volume-swipe.test.js` (CI: JavaScript job).
const test = require('node:test');
const assert = require('node:assert/strict');
const { TOUCH_VOLUME, VolumeSwipe: V } = require('../static/js/volume-swipe.js');
const { width, swipes } = require('../shared/cases/volume-swipe.json');

/** The finger's places [ms, x, y] -> every volume that is given, and the one at the end. `levels`: what the device says meanwhile, [ms, volume]. */
function swipe(level, max, moves, lifted = moves.at(-1)[0], levels = []) {
  const s = V.start(0, 0, 0, level, { min: 0, max, width });
  const gives = [];
  const said = [...levels];
  let known = level;
  for (const [at, x, y] of moves) {
    if (!V.moves(s, x, y, at)) continue;
    while (said.length && said[0][0] <= at) {
      known = said.shift()[1];
      if (known !== null) V.heard(s, known);
    }
    if (known === null) V.skip(s, x, y, at);
    else known = V.to(s, x, y, at);
    gives.push(known);
  }
  return { gives, is: s.moved ? V.lift(s, lifted) ?? gives.at(-1) : null };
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
  for (const c of swipes) assert.deepEqual(swipe(c.level, c.max, c.moves, c.lifted, c.levels), { gives: c.gives, is: c.is }, c.name);
});

test('up or down: never more than one step from where it was in the first 250 ms, however it goes', () => {
  for (const [max, step] of [[100, 5], [60, 5], [50, 5], [40, 4], [12, 1], [4, 1]]) {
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

test('up or down: one step at most in any quarter of a second, at any speed and with uneven events', () => {
  let seed = 7;
  const random = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
  for (const wide of [96, 128, 300]) for (let n = 0; n < 4000; n++) {
    const s = V.start(0, 0, 0, 30, { min: 0, max: 100, width: wide });
    const [speed, uneven, bends] = [0.1 + random() * 2, random(), random() * 0.5];
    const given = [[0, 30]];
    let [at, x, y] = [random() < 0.3 ? 900 : 0, 0, 0];
    const ends = at + 200 + random() * 900;
    while (at < ends) {
      const dt = 4 + random() * 20;
      const way = speed * dt * (1 + uneven * (random() * 2 - 1));
      [at, x, y] = [at + dt, x + way * bends, y - way];
      if (V.moves(s, x, y, at)) given.push([at, V.to(s, x, y, at)]);
    }
    for (const [i, [now, v]] of given.entries()) {
      const lately = given.filter(([t], k) => k <= i && t > now - 249);
      assert.ok(v - Math.min(...lately.map(g => g[1])) <= 5, `${speed} px/ms on ${wide}: ${given.map(g => g[1])}`);
    }
  }
});

test('slow up or down is as it was', () => {
  for (const far of [-20, -60, -100, 60]) {
    const moves = straight(0, far, 1200);
    assert.ok(Math.abs(swipe(50, 100, moves).is - before(50, 100, moves)) <= 1, `${far}`);
  }
});

test('a beginning that is not clearly sideways is held too', () => {
  for (const wide of [96, 128, 300]) {
    const s = V.start(0, 0, 0, 30, { min: 0, max: 100, width: wide });
    for (const [at, x, y] of [[16, 20, -18], [32, 26, -60], [48, 28, -110], [64, 28, -160]]) assert.ok(V.moves(s, x, y, at) && V.to(s, x, y, at) <= 35);
  }
});

test('a quick slanted swipe is one step, also when its first places say otherwise', () => {
  for (const wide of [96, 128, 300]) for (const moves of [straight(100, -60, 100), straight(-60, 100, 80), [[16, 20, -5], [32, 28, -50], [48, 30, -110], [64, 30, -160]]]) {
    const s = V.start(0, 0, 0, 30, { min: 0, max: 100, width: wide });
    for (const [at, x, y] of moves) if (V.moves(s, x, y, at)) assert.ok(Math.abs(V.to(s, x, y, at) - 30) <= 5, `${wide}: ${moves}`);
  }
});

test('too loud and straight back: quieter at once, also with a little up or down as it turns', () => {
  for (const wide of [96, 300]) for (const turn of [[0, 0], [0, 1], [1, 3], [0, -4]]) {
    const s = V.start(0, 0, 0, 10, { min: 0, max: 100, width: wide });
    let v;
    for (const [at, x, y] of [...straight(wide, 0, 160), [168, wide + turn[0], turn[1]], ...straight(-1.2 * wide, 0, 80, 16, 168).map(m => [m[0], wide + m[1], turn[1]])]) if (V.moves(s, x, y, at)) v = V.to(s, x, y, at);
    assert.ok(v <= 1, `${wide}, ${turn}: ${v}`);
  }
});

test('what was held for a swipe sideways is over after a rest, and when the device says another volume', () => {
  const right = () => {
    const s = V.start(0, 0, 0, 30, { min: 0, max: 100, width: 96 });
    for (const [at, x, y] of straight(52, 0, 48)) if (V.moves(s, x, y, at)) V.to(s, x, y, at);
    return s;
  };
  assert.ok(V.lift(right(), 50) > 60);
  assert.equal(V.lift(right(), 5000), null);
  assert.ok(V.to(right(), 60, 0, 5000) < 45, 'only what the last 8 px give');
  const s = right();
  V.heard(s, 10);
  assert.equal(V.lift(s, 60), null);
});

test('lifted after anything but a flick: nothing more is said', () => {
  for (const moves of [straight(200, 0, 100), straight(0, -20, 200), straight(0, -200, 900)]) {
    const s = V.start(0, 0, 0, 30, { min: 0, max: 100, width });
    for (const [at, x, y] of moves) if (V.moves(s, x, y, at)) V.to(s, x, y, at);
    assert.equal(V.lift(s, moves.at(-1)[0]), null);
  }
});

test('sideways is as it was', () => {
  for (const far of [-200, -30, -12, 12, 30, 59, 61, 200]) for (const ms of [16, 100, 249, 900]) for (const aside of [0, far / 5, -far / 5]) {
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

test('the numbers', () => assert.deepEqual([TOUCH_VOLUME.held, TOUCH_VOLUME.flick, TOUCH_VOLUME.step, TOUCH_VOLUME.still], [250, 0.5, 5, 6]));
