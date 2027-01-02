// The tiles of the decades (static/js/decades.js): a picture for each that is named, and its name in short for all others.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const ROOT = path.join(__dirname, '../static');
const page = vm.createContext({ Acts: { of() {} }, albums: [], playerState: null, esc: s => String(s).replace('<', '&lt;'), navigator: { language: 'en' }, location: { search: '' }, localStorage: { getItem: () => null }, document: { documentElement: {}, querySelectorAll: () => [], addEventListener() {} }, window: {}, URLSearchParams, Intl });
for (const f of ['js/texts.js', 'texts/en.js']) vm.runInContext(fs.readFileSync(path.join(ROOT, f), 'utf8'), page);
vm.runInContext(fs.readFileSync(path.join(ROOT, 'js/decades.js'), 'utf8'), page);
const Decades = vm.runInContext('Decades', page);

test('the pictures in the folder are those that are named, and each decade has something to show', () => {
  const folder = path.join(ROOT, 'decades'), files = fs.existsSync(folder) ? fs.readdirSync(folder).filter(f => /\.jpg$/.test(f)) : [];
  assert.equal(files.sort().join(), Array.from(Decades.pictures, of => `${of}.jpg`).sort().join());
  const shown = [[0, '&lt; 1950'], [1950, '50s'], [1990, '90s'], [2000, '00s'], [2020, '20s'], [2030, '30s']];
  for (const [of, word] of shown) assert.ok(Decades.pictureHtml(of).includes(Decades.pictures.includes(of) ? '<img' : `>${word}</span>`), word);
});
