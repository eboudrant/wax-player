// The arithmetic of the particles (static/wax-design/particles.js): run with `node --test tests/particles.test.js` (CI: JavaScript job).
const test = require('node:test');
const assert = require('node:assert/strict');
const P = require('../static/wax-design/particles.js');

const AT = { x: 200, y: 400 };
const COLORS = ['liked', 'second'];
const ENDS = [(a, b) => a, (a, b) => b, (a, b) => (a + b) / 2];  // the smallest, the largest and the middle of every range

/** Runs a particle to its end: how long it took, and the places it went through. */
function run(p, dt = 1 / 60) {
  const places = [];
  let t = 0;
  while (P.step(p, dt)) {
    t += dt;
    places.push({ x: p.x, y: p.y, alpha: p.alpha });
    assert.ok(t < 10, 'a particle must end');
  }
  return { t, places };
}

test('a like is over in a second and a half', () => {
  for (const r of ENDS) for (let i = 0; i < 8; i++) assert.ok(run({ ...P.NEW, ...P.heart(i, AT, COLORS, r) }).t < 1.5);
});

test('the hearts rise and stay near the button', () => {
  for (const r of ENDS) {
    const { places } = run({ ...P.NEW, ...P.heart(0, AT, COLORS, r) });
    const end = places.at(-1);
    assert.ok(end.y < AT.y - 40 && end.y > AT.y - 260, `ends at ${end.y}`);
    assert.ok(places.every(p => Math.abs(p.x - AT.x) < 90));
  }
});

test('a heart fades away at the end, never jumps out', () => {
  const { places } = run({ ...P.NEW, ...P.heart(0, AT, COLORS, ENDS[2]) });
  assert.equal(places[0].alpha, 1);
  assert.ok(places.at(-1).alpha < 0.1);
  assert.ok(places.every((p, i) => !i || p.alpha <= places[i - 1].alpha));
});

test('the same way at 30 and at 120 pictures a second', () => {
  const end = fps => run({ ...P.NEW, x: 0, y: 0, vx: 40, vy: -150, drag: 1.1, weight: -20, life: 1 }, 1 / fps).places.at(-1);
  const [a, b] = [end(30), end(120)];
  assert.ok(Math.hypot(a.x - b.x, a.y - b.y) < 6);
});

test('a particle waits for its turn where it is', () => {
  const p = { ...P.NEW, x: 5, y: 5, vy: -100, delay: 0.1 };
  assert.ok(P.step(p, 0.05));
  assert.deepEqual([p.x, p.y, p.age], [5, 5, 0]);
});

test('a broken heart: two halves tip apart and fall, with crumbs, in a second', () => {
  for (const r of ENDS) {
    const [left, right, ...crumbs] = Array.from({ length: 7 }, (_, i) => ({ ...P.NEW, ...P.piece(i, AT, COLORS, r) }));
    assert.deepEqual([left.shape, right.shape, ...new Set(crumbs.map(c => c.shape))], ['left', 'right', 'crumb']);
    assert.deepEqual([left.x, left.y], [right.x, right.y]);  // whole at first
    const [a, b] = [run(left), run(right)];
    assert.ok(a.t < 1 && b.t < 1);
    assert.ok(b.places.at(-1).x - a.places.at(-1).x > 40);
    assert.ok(left.turn < 0 && right.turn > 0);
    assert.ok(a.places.at(-1).y > AT.y, 'ends lower than the button');
    for (const c of crumbs) assert.ok(run(c).t < 1);
  }
});
