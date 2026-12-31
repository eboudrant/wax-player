// Bookmarks as dots on the timeline (static/js/mark-dots.js): run with `node --test tests/mark-dots.test.js` (CI: JavaScript job).
const test = require('node:test');
const assert = require('node:assert/strict');
const { MarkDots: M } = require('../static/js/mark-dots.js');
const cases = require('../shared/cases/bookmark-dots.json');

for (const c of cases.groups) test(`groups, ${c.what}`, () => assert.deepEqual(M.groups(c.dots).map(g => [...g.dots, g.at]), c.groups));

for (const c of cases.drag) test(`a drag, ${c.what}`, () => {
  const all = M.groups(c.dots);
  let is = { held: -1, began: M.near(all, c.x[0], M.CATCH) };
  assert.deepEqual(c.x.map(x => (is = M.drag(all, x, is.held, is.began)).held), c.held);
});

for (const c of cases.tap) test(`a tap, ${c.what}`, () => assert.deepEqual(c.x.map(x => M.near(M.groups(c.dots), x, M.TAP)), c.hit));

test('the zoomed piece: at least 48 apart, in order, inside; wider only when there are too many', () => {
  for (const [times, room] of [[[0, 5], 300], [[5290, 5402], 272], [[0, 1, 100], 300], [[0, 5, 10, 400, 401], 300], [[0, 0, 0], 300], [[...Array(20).keys()], 300]]) {
    const { wide, at } = M.spread(times, room, 34);
    assert.equal(at.length, times.length);
    at.slice(1).forEach((x, i) => assert.ok(x - at[i] >= 48 - 1e-9, `${times}: ${at}`));
    assert.ok(at[0] >= 34 - 1e-9 && at.at(-1) <= wide - 34 + 1e-9);
    assert.equal(wide > room, times.length > 5);
  }
});
