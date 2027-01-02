// The tiles of the decades (static/js/decades.js): a picture for each that is named, and a drawing for all others.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const ROOT = path.join(__dirname, '../static');
const page = vm.createContext({ Acts: { of() {} }, albums: [], playerState: null });
vm.runInContext(fs.readFileSync(path.join(ROOT, 'js/decades.js'), 'utf8'), page);
const Decades = vm.runInContext('Decades', page);

test('the pictures in the folder are those that are named, and each decade has something to show', () => {
  const folder = path.join(ROOT, 'decades'), files = fs.existsSync(folder) ? fs.readdirSync(folder).filter(f => /\.jpg$/.test(f)) : [];
  assert.equal(files.sort().join(), Array.from(Decades.pictures, of => `${of}.jpg`).sort().join());
  for (const of of [0, 1950, 1960, 1970, 1980, 1990, 2000, 2010, 2020]) assert.match(Decades.pictureHtml(of), Decades.pictures.includes(of) ? /<img/ : /<svg/);
  assert.match(Decades.pictureHtml(2030), /<svg/);
});
