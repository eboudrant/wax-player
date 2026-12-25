// The VU meters' scale and needle (static/js/meter-scale.js): run with `node --test tests/meter-scale.test.js` (CI: JavaScript job).
// Levels are invented: short-term RMS profiles like those of records of three loudnesses, run through the page's own
// needle, then read where the needle sat.
const test = require('node:test');
const assert = require('node:assert/strict');
const S = require('../static/js/meter-scale.js');

const FACES = ['warm', 'blue'];

/** dBFS levels (20 a second) -> the server's bytes (server/meters.py): the same on both sides. */
function bytes(levels) {
  const out = new Uint8Array(levels.length * 4);
  levels.forEach((db, i) => out.fill(Math.max(0, Math.min(255, Math.round((db + 60) * 4))), i * 4, i * 4 + 4));
  return out;
}

/** Run the needle over dBFS levels: where it sat, 60 times a second, and how far it moved in all. */
function needleOver(levels, face = 'warm', { sensitivity = 100, place = null, averaged = true } = {}) {
  const db = averaged ? S.levels(bytes(levels), 0) : levels;
  const n = { x: 0, v: 0 };
  const xs = [];
  let moved = 0;
  for (let t = 0; t < levels.length / 20; t += 1 / 60) {
    const level = S.levelAt(db, t * 20);
    const before = n.x;
    S.swing(n, place ? place(level) : S.needle(level, face, sensitivity), 1 / 60);
    moved += Math.abs(n.x - before);
    xs.push(n.x);
  }
  xs.sort((a, b) => a - b);
  return { xs, moved: moved / (levels.length / 20) };
}

const pct = (xs, p) => xs[Math.floor(xs.length * p)];
const share = (xs, from) => xs.filter(x => x >= from).length / xs.length;

/** A pretend track: a level that wanders around `mean` dBFS RMS (beats, verses, a quieter bridge), never above `top`. */
function track(mean, swing, top = -2, seconds = 120) {
  const out = [];
  for (let i = 0; i < seconds * 20; i++) {
    const beat = Math.sin(i * 1.7) * swing * 0.5;
    const phrase = Math.sin(i / 37) * swing * 0.4;
    const bridge = i > seconds * 12 && i < seconds * 14 ? -swing : 0;
    out.push(Math.min(top, mean + beat + phrase + bridge));
  }
  return out;
}

const LOUD = track(-10, 6, -3);      // a loud modern master: about -10 dBFS RMS, little dynamics
const TYPICAL = track(-15, 9, -5);   // most records
const QUIET = track(-21, 12, -8);    // a dynamic, quiet recording

test('0 dB on the dial is 0 dBFS RMS: the level shown is the level in the file', () => {
  assert.equal(S.REF_DBFS, 0);
  assert.equal(S.reading(-12), -12);
  for (const face of FACES) {
    assert.equal(S.needle(-12, face), S.travel(-12, face), 'at 100% the needle points at its level');
    assert.ok(S.needle(-3.01, face) < S.travel(0, face), 'a full-scale sine reads -3: short of the red');
  }
});

test('the dial: from one end to the other, silence on the peg', () => {
  for (const face of FACES) {
    assert.equal(S.travel(S.SCALE_MIN[face], face), 0);
    assert.equal(S.travel(3, face), 1);
    assert.equal(S.travel(-Infinity, face), S.LOW);
    assert.equal(S.travel(NaN, face), S.LOW);
    assert.equal(S.travel(-90, face), S.LOW, 'below the start: on the peg');
    assert.equal(S.travel(20, face), S.HIGH, 'far above the end: on the far peg');
  }
  assert.equal(S.travel(-20, 'unknown'), S.travel(-20, 'warm'), 'an unknown face: the warm scale');
});

test('spaced as on a real meter: each 10 dB is wider than the 10 dB below it, the middle is where music is', () => {
  for (const face of FACES) {
    let last = 0;
    for (let db = S.SCALE_MIN[face]; db < 0; db += 10) {
      const step = S.travel(db + 10, face) - S.travel(db, face);
      assert.ok(step > last, `${face}: ${db} to ${db + 10} dB is ${step.toFixed(3)} of the dial, more than ${last.toFixed(3)}`);
      last = step;
    }
    assert.ok(S.travel(-10, face) > 0.5 && S.travel(-16, face) < 0.5, `${face}: the middle of the dial is between -16 and -10 dB`);
    assert.ok(S.travel(0, face) > 0.85 && S.travel(0, face) < 0.92, `${face}: the red keeps a small part at the end`);
  }
  for (const db of [-8, -12, -16, -20]) {
    assert.ok(Math.abs(S.travel(db, 'warm') - S.travel(db, 'blue')) < 0.05, `the same music in the same place on both faces (${db} dB)`);
  }
});

test('loud, typical and quiet records swing around the middle, louder ones higher, never in the top quarter for long', () => {
  for (const face of FACES) {
    const runs = [LOUD, TYPICAL, QUIET].map(l => needleOver(l, face).xs);
    const medians = runs.map(xs => pct(xs, 0.5));
    const seen = `${face}: ${medians.map(m => m.toFixed(2))}`;
    assert.ok(medians[0] > medians[1] && medians[1] > medians[2], `louder records read higher (${seen})`);
    assert.ok(medians[0] > 0.5 && medians[0] < 0.65, `a loud master a little above the middle (${seen})`);
    assert.ok(medians[1] > 0.38 && medians[1] < 0.52, `most records just below it (${seen})`);
    assert.ok(medians[2] > 0.25 && medians[2] < 0.42, `a quiet one at about a third (${seen})`);
    for (const xs of runs) {
      assert.ok(share(xs, 0.75) < 0.05, 'the top quarter is for the loudest moments');
      assert.equal(share(xs, S.travel(0, face)), 0, 'short of the red');
    }
  }
});

test('even steps of dB put a loud master in the top quarter of the blue dial: the reason for the change', () => {
  const even = db => Math.max(S.LOW, (db + 60) / 63);
  const before = needleOver(LOUD, 'blue', { place: even, averaged: false }).xs;
  assert.ok(pct(before, 0.5) > 0.75, `before: ${pct(before, 0.5).toFixed(2)}`);
  assert.ok(share(before, 0.75) > 0.5);
  assert.ok(pct(needleOver(LOUD, 'blue').xs, 0.5) < 0.65);
});

test('the levels are averaged on 250 ms, both ways: a calmer needle that is not late', () => {
  const hit = Array(41).fill(-30);
  hit[20] = -10;
  const avg = S.levels(bytes(hit), 0);
  assert.equal(avg.length, 41);
  assert.equal(avg.indexOf(Math.max(...avg)) <= 20 && avg[18] === avg[22], true, 'the same on each side of the hit');
  assert.ok(Math.abs(avg[20] - 10 * Math.log10((0.1 + 4 * 0.001) / 5)) < 0.1, 'an average of power');
  assert.ok(Math.abs(avg[17] + 30) < 0.01 && Math.abs(avg[23] + 30) < 0.01, 'two frames each side, no more');
  const steady = S.levels(bytes(Array(20).fill(-14)), 1);
  assert.ok(steady.every(db => Math.abs(db + 14) < 0.01), 'a steady level is itself, to the ends of the track');
  for (const face of FACES) {
    const calm = needleOver(LOUD, face).moved, raw = needleOver(LOUD, face, { averaged: false }).moved;
    assert.ok(calm < raw * 0.8, `${face}: ${calm.toFixed(2)} of the dial a second, ${raw.toFixed(2)} without the average`);
  }
});

test('silence and the ends of a track: the needle rests', () => {
  const db = S.levels(bytes([-60, -60, -60, -60, -60, -60, -20, -20]), 0);
  assert.equal(S.levelAt(db, 0), -Infinity);
  assert.equal(S.levelAt(db, -1), -Infinity, 'before the start (the device\'s delay)');
  assert.equal(S.levelAt(db, 8), -Infinity, 'past the end');
  assert.equal(S.levelAt(db, NaN), -Infinity);
  assert.ok(Math.abs(S.levelAt(db, 7.5) + 20) < 2, 'the last frame holds');
  assert.equal(S.levelAt(S.levels(new Uint8Array(0), 0), 0), -Infinity, 'no levels');
});

test('the swing: 99% of a level in about 300 ms, a small overshoot, between the pegs', () => {
  const n = { x: 0, v: 0 };
  S.swing(n, 0.5, 0.3);
  assert.ok(Math.abs(n.x - 0.5) < 0.01, `after 300 ms: ${n.x.toFixed(3)}`);
  let top = 0;
  for (let i = 0; i < 60; i++) { S.swing(n, 0.5, 1 / 60); top = Math.max(top, n.x); }
  assert.ok(top < 0.5 * 1.02, `overshoot: ${top.toFixed(3)}`);
  for (let i = 0; i < 60; i++) S.swing(n, 5, 1 / 60);
  assert.equal(n.x, S.HIGH);
  for (let i = 0; i < 60; i++) S.swing(n, -5, 1 / 60);
  assert.equal(n.x, S.LOW);
});

test('sensitivity, per device: the share of its way the needle goes, at rest nothing changes', () => {
  for (const face of FACES) {
    assert.ok(Math.abs(S.needle(-12, face, 80) - 0.8 * S.travel(-12, face)) < 1e-9);
    assert.ok(S.needle(-12, face, 130) > S.needle(-12, face, 100));
    assert.equal(S.needle(-Infinity, face, 130), S.LOW, 'silence rests, whatever the setting');
    assert.equal(S.needle(-Infinity, face, 50), S.LOW);
    assert.equal(S.needle(3, face, 130), S.HIGH, 'never past the far peg');
    assert.ok(pct(needleOver(LOUD, face, { sensitivity: 80 }).xs, 0.5) < pct(needleOver(LOUD, face).xs, 0.5));
  }
});

test('the shared cases (shared/cases/meters.json)', () => {
  const given = require('../shared/cases/meters.json');
  const near = (a, b, what) => assert.ok(a === b || Math.abs(a - b) < 1e-5, `${what}: ${a}, not ${b}`);
  const read = v => (v === null ? -Infinity : v);  // null: silence
  for (const c of given.dial) near(S.needle(read(c.db), c.face, c.sensitivity), c.at, `${c.face} ${c.db} dB at ${c.sensitivity}%`);
  const db = [0, 1].map(ch => S.levels(new Uint8Array(Buffer.from(given.levels.base64, 'base64')), ch, given.levels.rate));
  given.levels.left.forEach((v, i) => near(db[0][i], v, `left ${i}`));
  given.levels.right.forEach((v, i) => near(db[1][i], v, `right ${i}`));
  for (const c of given.levels.at) near(S.levelAt(db[0], c.frame), read(c.left), `at ${c.frame}`);
  const n = { x: 0, v: 0 };
  for (const c of given.swing) {
    if (c.seconds) S.swing(n, c.target, c.seconds);
    for (let i = 0; i < c.frames; i++) S.swing(n, c.target, 1 / 60);
    near(n.x, c.at, `towards ${c.target}`);
  }
  const track = S.levels(new Uint8Array(Buffer.from(given.track.base64, 'base64')), 0, given.track.rate);
  for (const { face, at } of given.track.faces) {
    const m = { x: 0, v: 0 };
    for (let f = 0; f < at.length * 100; f++) {
      S.swing(m, S.needle(S.levelAt(track, f / 3), face), 1 / 60);
      if (f % 100 === 99) near(m.x, at[(f - 99) / 100], `${face}, picture ${f}`);
    }
  }
});
