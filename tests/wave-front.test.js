const test = require('node:test');
const assert = require('node:assert/strict');
const WaveFront = require('../static/js/wave-front.js');

/** Pieces as they come: [[ms, seconds known], ...]; where the front is every 100 ms. */
function run(pieces, { dur = 9000, until = 500_000, whole = null, at = 0 } = {}) {
  const [[start, known], ...rest] = pieces, f = WaveFront.begin(start, at, known), seen = [];
  for (let now = start; now <= until; now += 100) {
    while (rest.length && rest[0][0] <= now) WaveFront.more(f, now, rest.shift()[1]);
    if (whole !== null && now >= whole && !f.ends) WaveFront.whole(f, now, dur);
    const goes = WaveFront.move(f, now, dur);
    seen.push({ now, at: f.at, known: f.known, goes });
    if (!goes) break;
  }
  return seen;
}
const steps = seen => seen.slice(1).map((s, i) => s.at - seen[i].at);
const even = (n, every, by, late = () => 0) => Array.from({ length: n }, (_, i) => [i * every + late(i), (i + 1) * by]);

test('it never stands still and never runs ahead of what is here', () => {
  const seen = run(even(40, 11_000, 225), { until: 440_000, whole: 440_000 });
  assert.ok(steps(seen).every(d => d > 0));
  assert.ok(seen.every(s => s.at <= s.known));
});

test('once it runs, its speed changes little from piece to piece', () => {
  const seen = run(even(40, 11_000, 225), { until: 430_000 }).filter(s => s.now > 60_000);
  const d = steps(seen), mean = d.reduce((a, b) => a + b) / d.length;
  assert.ok(Math.max(...d) < mean * 1.35 && Math.min(...d) > mean * 0.65, `${Math.min(...d) / mean} to ${Math.max(...d) / mean}`);
});

test('pieces that come unevenly, and one that is very late: slower, and still going', () => {
  const late = i => (i % 3 === 1 ? 4000 : i % 3 === 2 ? -3000 : 0) + (i >= 20 ? 45_000 : 0);
  const seen = run(even(40, 11_000, 225, late), { until: 480_000 });
  assert.ok(steps(seen).every(d => d > 0));
  assert.ok(seen.every(s => s.at <= s.known));
});

test('all of it is here: the rest in a moment, then it is over', () => {
  const seen = run(even(40, 11_000, 225), { whole: 440_000 }), last = seen.at(-1);
  assert.equal(last.goes, false);
  assert.ok(last.at >= 9000 * (1 + WaveFront.SLOPE) - 1e-6);
  assert.ok(last.now - 440_000 < 2 * WaveFront.ENDS_MS, `${last.now - 440_000} ms`);
  assert.equal(WaveFront.stands({ at: last.at }, 9000, 9000), 1, 'the last bar stands');
});

test('a short one that is there at once is still seen to grow', () => {
  const seen = run([[0, 300], [1000, 600]], { dur: 600, whole: 1500 });
  assert.ok(seen.at(-1).now > 2500 && seen.at(-1).now < 12_000, `${seen.at(-1).now} ms`);
  assert.ok(Math.max(...steps(seen)) <= 600 / WaveFront.WHOLE_MS * 100 * 1.01 + 1e-9 || seen.at(-1).now > 2500);
});

test('a page that was away, or a finger on it', () => {
  const f = WaveFront.begin(0, 0, 225);
  for (let now = 0; now < 5000; now += 100) WaveFront.move(f, now, 9000);
  const at = f.at;
  WaveFront.move(f, 9000, 9000, true);
  assert.equal(f.at, at, 'nothing moves under a finger');
  WaveFront.move(f, 9100, 9000);
  assert.ok(f.at - at < 20, 'nor is it made up for afterwards');
  WaveFront.move(f, 3_600_000, 9000);
  assert.ok(f.at > at && f.at <= 225, 'an hour away: as far as is known, no farther');
});

test('the slope: flat before it, whole behind it, rising in between', () => {
  const f = { at: 4000 }, at = s => WaveFront.stands(f, s, 9000);
  assert.deepEqual([at(4000), at(5000), at(0), at(4000 - 9000 * WaveFront.SLOPE)], [0, 0, 1, 1]);
  assert.ok(at(3900) < at(3700) && at(3700) < at(3500));
});

test('the cases that every client follows', () => {
  const { cases, stands } = require('../shared/cases/wave-front.json');
  for (const c of cases) {
    for (const every of [50, 16, 33]) {  // however often it is drawn
      const [[start, known], ...rest] = c.pieces, f = WaveFront.begin(start, c.from, known), looks = [...c.at];
      let over = null;
      for (let now = start; looks.length; now += every) {
        while (rest.length && rest[0][0] <= now) WaveFront.more(f, now, rest.shift()[1]);
        if (c.whole !== null && now >= c.whole && !f.ends) WaveFront.whole(f, now, c.duration);
        if (!WaveFront.move(f, now, c.duration)) over ??= now;
        if (now < looks[0][0]) continue;
        const [ms, at] = looks.shift();
        assert.ok(Math.abs(f.at - at) <= c.duration * 0.01, `${c.what}: ${f.at} at ${ms} ms, not ${at}`);
      }
      assert.ok(c.over_at === undefined ? over === null : Math.abs(over - c.over_at) <= 250, `${c.what}: over at ${over}`);
    }
  }
  for (const s of stands) assert.ok(Math.abs(WaveFront.stands({ at: s.front }, s.second, s.duration) - s.height) < 0.002);
});
