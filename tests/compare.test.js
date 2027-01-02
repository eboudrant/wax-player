// Two albums compared (static/js/compare.js): which track is which, what differs, and the sentence at the top. All names are invented.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const read = f => fs.readFileSync(path.join(__dirname, '../static', f), 'utf8');
const document = { addEventListener() {}, getElementById: () => null, querySelectorAll: () => [], documentElement: {} };
const page = vm.createContext({ Acts: { of() {}, add() {} }, document, window: { addEventListener() {}, matchMedia: () => ({ matches: false }) }, localStorage: { getItem: () => null, setItem() {} }, location: { search: '', hash: '' }, navigator: { language: 'en-US', languages: ['en-US'] }, URLSearchParams, Intl });
for (const f of ['js/texts.js', 'texts/en.js', 'js/helpers.js', 'js/library.js', 'js/browse.js', 'js/compare.js']) vm.runInContext(read(f), page);
const Compare = vm.runInContext('Compare', page);

const track = (track_no, title, duration = 200, more = {}) => ({ track_no, disc_no: 0, title, duration, codec: 'flac', sample_rate: 44100, bits: 16, ...more });
const album = (...titles) => titles.map((t, i) => track(i + 1, t, 180 + i * 7));
const said = rows => rows.map(r => `${r.left?.title ?? '-'} | ${r.right?.title ?? '-'}${r.differs.length ? ` (${r.differs.join()})` : ''}`);

test('the same album with one track more', () => {
  const left = album('Harbour', 'Lanterns', 'Kettle Song'), right = [...album('harbour', 'Lanterns', 'Kettle Song (with Mara)'), track(4, 'Harbour (Remix)', 400)];
  right[0].duration += 0.9;
  const rows = Compare.pairs(left, right);
  assert.deepEqual(said(rows), ['Harbour | harbour', 'Lanterns | Lanterns', 'Kettle Song | Kettle Song (with Mara) (title)', '- | Harbour (Remix)']);
  assert.equal(Compare.sum(rows), 'The same 3 tracks, one with another title. The right one has 1 more: Harbour (Remix).');
});

test('a track more at the beginning moves nothing, one that was moved says so', () => {
  const rows = Compare.pairs(album('A', 'B', 'C', 'D'), album('Intro', 'A', 'B', 'C', 'D').map((t, i) => ({ ...t, duration: 173 + i * 7 })));
  assert.deepEqual(said(rows), ['- | Intro', 'A | A', 'B | B', 'C | C', 'D | D']);
  const moved = Compare.pairs(album('A', 'B', 'C', 'D'), [track(1, 'D', 201), track(2, 'A', 180), track(3, 'B', 187), track(4, 'C', 194)]);
  assert.deepEqual(said(moved), ['A | A', 'B | B', 'C | C', 'D | D (place)']);
  assert.equal(Compare.sum(moved), 'The same 4 tracks.');
});

test('a length from three seconds on, another quality, and two with one title', () => {
  const rows = Compare.pairs([track(1, 'Interlude', 30), track(2, 'Song', 200), track(3, 'Interlude', 45)],
    [track(1, 'Interlude', 32.9), track(2, 'Song', 203, { bits: 24, sample_rate: 96000 }), track(3, 'Interlude', 45)]);
  assert.deepEqual(said(rows), ['Interlude | Interlude', 'Song | Song (length,quality)', 'Interlude | Interlude']);
});

test('other songs in the same places are not taken for each other', () => {
  const rows = Compare.pairs([track(1, 'A', 100), track(2, 'B', 200)], [track(1, 'X', 130), track(2, 'Y', 260), track(3, 'B', 200)]);
  assert.deepEqual(said(rows), ['- | X', '- | Y', 'A | -', 'B | B']);
  assert.equal(Compare.sum(rows), '1 track is the same. 1 only on the left, 2 only on the right.');
  assert.equal(Compare.sum(Compare.pairs([track(1, 'A', 100)], [track(1, 'X', 130)])), 'No track is the same.');
  assert.equal(Compare.sum(Compare.pairs([], [])), 'No track is the same.');
});

test('files without a number are not taken for each other', () => {
  const rows = Compare.pairs([track(0, 'Apple', 200), track(0, 'Berry', 241)], [track(0, 'Zebra', 201), track(0, 'Yak', 240), track(0, 'Berry', 241)]);
  assert.equal(Compare.sum(rows), '1 track is the same. 1 only on the left, 2 only on the right.');
});

test('the facts are compared as they are shown', () => {
  const one = { year: 1994, format: 'FLAC 16/44.1', track_count: 16, duration: 3165.7, genre: 'Rock', plays: 0, labels: [{ name: 'Moth' }], tags: [], path: '/music/a', added_at: 1714700000 };
  const facts = Compare.facts(one, { ...one, duration: 3166.4, genre: 'rock', plays: 1, path: '/music/b', labels: [] });
  const of = key => facts.find(f => f.key === key);
  assert.equal(facts.filter(f => !f.same).map(f => f.key).join(), 'plays,label,folder');
  assert.deepEqual([of('plays').left, of('plays').right, of('label').right], ['0 plays', '1 play', '']);
  assert.equal(of('tags'), undefined, 'neither has one');
});

test('two boxes of a thousand tracks are paired at once', () => {
  const box = Array.from({ length: 1000 }, (_, i) => track(i % 20 + 1, `Song ${i}`, 200 + i % 7, { disc_no: Math.floor(i / 20) + 1 }));
  const from = process.hrtime.bigint();
  assert.equal(Compare.pairs(box, [...box].reverse()).filter(r => r.left && r.right).length, 1000);
  assert.ok(Number(process.hrtime.bigint() - from) / 1e6 < 1500);
});
