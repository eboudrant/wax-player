// What a device is, for its icon (static/js/devicekinds.js). Run: node --test tests/devicekinds.test.js
const test = require('node:test');
const assert = require('node:assert/strict');
const K = require('../static/js/devicekinds.js');

const web = name => ({ udn: 'browser:x', browser: true, model: 'Web browser', name });

test('a client says what it is, and its name does not change that', () => {
  assert.equal(K.of({ browser: true, model: 'Phone', name: "Kim's iPad" }), 'phone');
  assert.equal(K.of({ browser: true, model: 'Tablet', name: 'Kitchen' }), 'tablet');
});

test('a browser is known by its name', () => {
  const kinds = { 'Safari on iPhone': 'phone', 'Chrome on Android': 'phone', 'Safari on iPad': 'tablet', 'Safari on Mac': 'computer', 'Edge on Windows': 'computer', Browser: 'computer', '': 'computer' };
  for (const [name, kind] of Object.entries(kinds)) assert.equal(K.of(web(name)), kind, name);
});

test('a player of the house keeps the speaker, whatever it is called', () => {
  assert.equal(K.of({ udn: 'uuid:1', model: 'Phone', name: 'Android iPhone iPad' }), '');
  assert.equal(K.icon(K.of(null)), 'bi-speaker');
  assert.equal(K.icon('something new'), 'bi-speaker');
  assert.equal(K.icon('', true), 'bi-speaker-fill');
});

test('the chosen one is filled, and the icons are there', () => {
  const fs = require('node:fs'), vendor = require('node:path').join(__dirname, '../static/vendor');
  const css = fs.readFileSync(`${vendor}/${fs.readdirSync(vendor).find(d => d.startsWith('bootstrap-icons'))}/bootstrap-icons.min.css`, 'utf8');
  for (const kind of ['', 'phone', 'tablet', 'computer']) for (const chosen of [false, true]) assert.ok(css.includes(`.${K.icon(kind, chosen)}::before`), K.icon(kind, chosen));
});

test('out of reach: only the one that this page plays on, and only when the player says so', () => {
  const r = web('Safari on iPad'), at = (connected, udn = r.udn) => ({ connected, renderer: { udn } });
  assert.equal(K.gone(r, at(false)), true);
  assert.equal(K.gone(r, at(true)), false);
  assert.equal(K.gone(r, at(false, 'browser:y')), false);
  assert.equal(K.gone(r, null), false);
  assert.equal(K.gone(r, { renderer: r }), false);  // not said yet
  assert.equal(K.gone({ udn: 'uuid:1' }, at(false, 'uuid:1')), false);  // a player of the house has its own words
});
