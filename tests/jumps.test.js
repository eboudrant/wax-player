// 10 seconds back and forward, added up (static/js/jumps.js): run with `node --test tests/jumps.test.js` (CI: JavaScript job).
const test = require('node:test');
const assert = require('node:assert/strict');
globalThis.Acts = { of() {} };
const { Jumps: J } = require('../static/js/jumps.js');
const taps = require('../shared/cases/jump-taps.json'), jumps = require('../shared/cases/jump.json');

for (const c of taps.cases) test(`taps, ${c.what}`, () => {
  let sum = 0;
  assert.deepEqual(c.taps.map(way => (sum = J.add(c.at, sum, way * J.STEP, c.duration))), c.sums);
  assert.equal(J.to(c.at, sum, c.duration), c.to);
});

for (const c of jumps.cases) test(`shown where the server goes, ${c.name}`, () => assert.equal(J.to(c.at, c.by, c.duration), c.to));
