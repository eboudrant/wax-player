// The VU meters' scale (static/js/meter-scale.js): run with `node --test tests/meter-scale.test.js` (CI: JavaScript job).
// Levels are invented: short-term RMS profiles like those of records of three loudnesses, run through the same needle
// (spring) as nowplaying.js, then read where the needle sat.
const test = require('node:test');
const assert = require('node:assert/strict');
const S = require('../static/js/meter-scale.js');

const OMEGA = 2 * Math.PI * 2.1; // nowplaying.js: 99% of a level in 300 ms ...
const DAMPING = 0.8; // ... with a 1.1% overshoot

/** Run the needle over dBFS levels (20 a second, as server/meters.py measures them): where it sat, 60 times a second. */
function needleOver(levels, face = 'warm') {
  let x = 0, v = 0;
  const out = [];
  for (let t = 0; t < levels.length / 20; t += 1 / 60) {
    const target = S.needle(levels[Math.floor(t * 20)], face);
    for (let left = 1 / 60; left > 0; left -= 1 / 240) {
      const h = Math.min(left, 1 / 240);
      v += (OMEGA * OMEGA * (target - x) - 2 * DAMPING * OMEGA * v) * h;
      x += v * h;
      if (x < S.LOW) { x = S.LOW; v = 0; }
      if (x > S.HIGH) { x = S.HIGH; v = 0; }
    }
    out.push(x);
  }
  return out.sort((a, b) => a - b);
}

const pct = (xs, p) => xs[Math.floor(xs.length * p)];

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

const LOUD = track(-9, 6, -3);       // a loud modern master: about -9 dBFS RMS, little dynamics
const TYPICAL = track(-14, 9, -5);   // most records
const QUIET = track(-21, 12, -8);    // a dynamic, quiet recording

test('0 dB on the dial is 0 dBFS RMS: the level shown is the level in the file', () => {
  assert.equal(S.REF_DBFS, 0);
  assert.equal(S.reading(-12), -12);
  assert.equal(S.needle(0), S.travel(0), 'full scale: where the red starts');
  assert.ok(S.needle(-3.01) < S.travel(0), 'a full-scale sine reads -3: short of the red');
});

test('the dial: even steps of dB between the faces\' ends, silence on the peg', () => {
  assert.equal(S.travel(-40), 0);
  assert.equal(S.travel(3), 1);
  assert.equal(S.travel(-40 + 43 / 2), 0.5);
  assert.equal(S.travel(-60, 'blue'), 0);
  assert.equal(S.travel(3, 'blue'), 1);
  assert.equal(S.travel(-Infinity), S.LOW);
  assert.equal(S.travel(NaN), S.LOW);
  assert.equal(S.travel(-90), S.LOW, 'below the start: on the peg');
  assert.equal(S.travel(20), S.HIGH, 'far above the end: on the far peg');
  assert.equal(S.travel(-20, 'unknown'), S.travel(-20, 'warm'), 'an unknown face: the warm scale');
});

test('loud, typical and quiet records sit in the middle of the dial, louder ones higher, none pinned', () => {
  const runs = [LOUD, TYPICAL, QUIET].map(l => needleOver(l));
  const medians = runs.map(xs => pct(xs, 0.5));
  assert.ok(medians[0] > medians[1] && medians[1] > medians[2], 'louder records read higher');
  for (const [i, xs] of runs.entries()) {
    assert.ok(pct(xs, 0.5) > 0.3 && pct(xs, 0.5) < 0.8, `median in the middle part: ${pct(xs, 0.5).toFixed(2)} (${i})`);
    assert.ok(pct(xs, 0.98) < S.travel(0), `peaks short of the red: ${pct(xs, 0.98).toFixed(2)} (${i})`);
    assert.equal(xs.filter(x => x >= 0.999).length, 0, 'never on the end of the dial');
  }
});

test('the blue face reads the same levels on its longer scale: higher on the dial, still short of the red', () => {
  for (const l of [LOUD, TYPICAL, QUIET]) {
    const warm = needleOver(l, 'warm'), blue = needleOver(l, 'blue');
    assert.ok(pct(blue, 0.5) > pct(warm, 0.5));
    assert.ok(pct(blue, 0.98) < S.travel(0, 'blue'));
  }
});

test('the old reference (-14 dBFS at 0 dB) pinned a loud master: the reason for the change', () => {
  const old = LOUD.map(db => db + 14);  // what the needle was given before, at full volume
  const xs = needleOver(old);
  assert.ok(xs.filter(x => x >= 0.999).length / xs.length > 0.3, 'a third of the time or more on the end');
});
