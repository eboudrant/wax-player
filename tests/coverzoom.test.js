// Two fingers on a cover: where it is drawn (static/js/coverzoom.js).
const test = require('node:test');
const assert = require('node:assert');
const { CoverZoom } = require('../static/js/coverzoom.js');

const rect = { left: 20, top: 100, width: 300, height: 300 };
const from = { x: 120, y: 200 };

test('the point between the fingers stays under them, while it grows and while it moves', () => {
  for (const [at, scale] of [[from, 1], [from, 2.5], [{ x: 160, y: 90 }, 1], [{ x: 40, y: 300 }, 3]]) {
    const { s, x, y } = CoverZoom.placed(rect, from, at, scale);
    assert.equal(s, scale);
    assert.equal(rect.left + x + s * (from.x - rect.left), at.x);
    assert.equal(rect.top + y + s * (from.y - rect.top), at.y);
  }
});

test('never smaller than its place, nor without an end', () => {
  assert.deepEqual(CoverZoom.placed(rect, from, from, 0.3), { s: 1, x: 0, y: 0 });
  assert.equal(CoverZoom.placed(rect, from, from, 50).s, 5);
});
