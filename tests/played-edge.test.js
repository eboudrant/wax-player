// Run: node --test tests/played-edge.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

/** playedEdge of helpers.js, for a screen with or without reduced motion. */
function load(still) {
  const code = fs.readFileSync(path.join(__dirname, '../static/js/helpers.js'), 'utf8');
  const cut = name => code.match(new RegExp(`^function ${name}\\((?:.*}$|[\\s\\S]*?^})`, 'm'))[0];
  const page = { window: { devicePixelRatio: 2, matchMedia: () => ({ matches: still }) }, Math };
  vm.runInNewContext(`${cut('motionOk')}\n${cut('playedEdge')}\nthis.edge = playedEdge;`, page);
  return page.edge;
}

test('a short track moves by less than a pixel at a time', () => {
  const edge = load(false);
  const steps = new Set(Array.from({ length: 60 }, (_, i) => edge(10 + i / 60, 60, 400)));
  assert.ok(steps.size > 50, `${steps.size} places in a second`);
});

test('reduced motion: whole pixels', () => {
  assert.equal(load(true)(30, 60, 400), 400);
  const steps = new Set(Array.from({ length: 60 }, (_, i) => load(true)(10 + i / 60, 60, 400)));
  assert.ok(steps.size < 16);
});

test('no duration, and the end', () => {
  const edge = load(false);
  assert.equal(edge(5, 0, 400), -1);
  assert.equal(edge(99, 60, 400), edge(60, 60, 400));
});
