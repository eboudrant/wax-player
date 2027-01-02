// The lyrics' sums (static/js/lyrics.js), and the cases that every client follows.
const test = require('node:test');
const assert = require('node:assert');
const LyricLines = require('../static/js/lyrics.js');
const cases = require('../server-kotlin/shared/cases/lyrics.json');

test('which line is sung: the cases of every client', () => {
  assert.ok(cases.line.length > 3);
  for (const c of cases.line) assert.equal(LyricLines.at(c.at.map(at => ({ at })), c.position), c.line, c.name);
});

const L = (at, text) => ({ at, text });

test('a pause is shown from five seconds on; in a shorter one the line before it stays', () => {
  const rows = LyricLines.shown([L(1, 'One'), L(4, ''), L(8.9, 'Two'), L(12, ''), L(17, 'Three'), L(20, '')]);
  assert.deepEqual(rows.map(r => [r.text, r.pause]), [['One', false], ['Two', false], ['', true], ['Three', false]]);
  assert.equal(LyricLines.sung(rows, 0.9), -1);
  assert.equal(LyricLines.sung(rows, 6), 0);
  assert.equal(LyricLines.sung(rows, 13), 2);
  assert.equal(LyricLines.sung(rows, 500), 3);
});

test('several empty lines are one pause', () => {
  assert.deepEqual(LyricLines.shown([L(1, 'One'), L(10, ''), L(13, ''), L(16, ' '), L(19, 'Two')]).map(r => [r.at, r.pause]), [[1, false], [10, true], [19, false]]);
});

test('the dots are lit one after the other', () => {
  const row = { at: 10, end: 16 };
  assert.deepEqual([9, 10, 11.9, 12, 14, 15.9, 30].map(pos => LyricLines.dots(row, pos)), [1, 1, 1, 2, 3, 3, 3]);
});

test('the top of the sung line at a third, a tall one higher, one taller than the box at its top', () => {
  assert.equal(LyricLines.scroll(500, 40, 300), 400);
  assert.equal(LyricLines.scroll(500, 250, 300), 450);
  assert.equal(LyricLines.scroll(500, 400, 300), 500);
});
