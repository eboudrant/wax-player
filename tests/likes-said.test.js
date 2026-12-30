// Run: node --test tests/likes-said.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

test('a like made on another screen is shown once, and only for the one who listens', () => {
  const code = fs.readFileSync(path.join(__dirname, '../static/js/album.js'), 'utf8');
  const shown = [];
  const page = { _likeGoing: () => null, Date, Map, Math, showLike: (kind, id, liked) => shown.push(`${kind} ${id} ${liked}`), onLikesChanged: () => shown.push('list') };
  vm.runInNewContext(`${code.match(/^const _likedHere[\s\S]*?^}/m)[0]}\nthis.said = likesSaid; this.here = _likedHere;`, page);
  const one = { n: 5, kind: 'album', id: 1, liked: true }, two = { n: 6, kind: 'track', id: 2, liked: false };
  page.said({});  // nobody is named, nothing is said
  page.said({ profile: 'main', likes: [one] });
  assert.deepEqual(shown, []);  // the page was read after it
  page.said({ profile: 'main', likes: [one, two] });
  page.said({ profile: 'main', likes: [one, two] });
  assert.deepEqual(shown, ['track 2 false', 'list']);
  page.here.set('track:3', Date.now());  // tapped here, twice: the first tap comes back late
  page.said({ profile: 'main', likes: [one, two, { n: 7, kind: 'track', id: 3, liked: true }] });
  assert.equal(shown.length, 2);
  page.said({ profile: 'other', likes: [two, { ...one, n: 9 }] });
  assert.equal(shown.length, 2);
  page.said({ profile: 'other' });  // an older server says nothing of likes
});
