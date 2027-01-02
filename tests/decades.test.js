// The tiles of the decades (static/js/decades.js): a picture for each that is named, and its name in short for all others.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const ROOT = path.join(__dirname, '../static');
const told = [];
const page = vm.createContext({ Acts: { of() {} }, albums: [], playerState: null, toast: words => told.push(words), Profiles: { me: () => page.who && { id: page.who } }, Hello: { can: async () => false }, Playlists: { decadesCame() {} }, esc: s => String(s).replace('<', '&lt;'), navigator: { language: 'en' }, location: { search: '' }, localStorage: { getItem: () => null }, document: { documentElement: {}, querySelectorAll: () => [], addEventListener() {} }, window: {}, URLSearchParams, Intl });
for (const f of ['js/texts.js', 'texts/en.js']) vm.runInContext(fs.readFileSync(path.join(ROOT, f), 'utf8'), page);
vm.runInContext(fs.readFileSync(path.join(ROOT, 'js/decades.js'), 'utf8'), page);
const Decades = vm.runInContext('Decades', page);

test('the pictures in the folder are those that are named, and each decade has something to show', () => {
  const folder = path.join(ROOT, 'decades'), files = fs.existsSync(folder) ? fs.readdirSync(folder).filter(f => /\.jpg$/.test(f)) : [];
  assert.equal(files.sort().join(), Array.from(Decades.pictures, of => `${of}.jpg`).sort().join());
  const shown = [[0, '&lt; 1950'], [1950, '50s'], [1990, '90s'], [2000, '00s'], [2020, '20s'], [2030, '30s']];
  for (const [of, word] of shown) assert.ok(Decades.pictureHtml(of).includes(Decades.pictures.includes(of) ? '<img' : `>${word}</span>`), word);
});

test('a tile counts as playing while what it started is on', () => {
  const run = code => vm.runInContext(code, page);
  run("albums = [{ id: 1, year: 1994 }, { id: 2, year: 1999 }, { id: 3, year: 2003 }, { id: 4, year: 1931 }]");
  const plays = (album_id, zone = 'a') => { run(`playerState = { zone: '${zone}', playing: true, track: { album_id: ${album_id} } }`); return Decades.now(); };
  Decades.begun({ playlist: 'decade-1990-main', shuffle: true }, { zone: 'a' });
  assert.equal(told.pop(), 'Playing the 1990s, shuffled');
  assert.deepEqual([plays(1), plays(2)], [1990, 1990]);
  assert.equal(plays(3), undefined, 'something else came into the queue');
  assert.equal(plays(1, 'b'), undefined, 'another device');
  Decades.begun({ album_id: 2 }, { zone: 'a' });
  assert.equal(plays(2), undefined, 'an album of those years, started by hand');
  Decades.begun({ playlist: 'decade-0000-main' }, { zone: 'a' });
  assert.deepEqual([plays(4), plays(1), told.length], [0, undefined, 0], 'played by year: nothing is said');
  page.who = 'sam';
  Decades.begun({ playlist: 'decade-1990-main', shuffle: true }, { zone: 'a' });
  assert.equal(plays(1), undefined, 'another person was chosen meanwhile');
  Decades.begun({ playlist: 'decade-1990-sam' }, { zone: 'a' });
  assert.equal(plays(1), 1990, 'each has their own');
});
