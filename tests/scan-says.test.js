// What the line under the top bar says of a scan (static/js/scan-says.js): run with `node --test tests/scan-says.test.js` (CI: JavaScript job).
const test = require('node:test');
const assert = require('node:assert/strict');
globalThis.Acts = { of() {} };
const S = require('../static/js/scan-says.js');

test('each part in words', () => {
  const says = (phase, more) => S.goes({ phase, total: 0, done: 0, ...more }, more?.time);
  assert.equal(says('walking'), 'Looking for music in your folders');
  assert.equal(says('reading tags', { done: 2668, total: 15325 }), `Reading your music: ${(2668).toLocaleString()} of ${(15325).toLocaleString()} files`);
  assert.equal(says('reading tags', { done: 0, total: 1, time: 'less than a minute left' }), 'Reading your music: 0 of 1 file, less than a minute left');
  assert.equal(says('grouping albums'), 'Putting the songs into albums');
  assert.equal(says('cover art'), 'Looking at the covers in your folders');
  assert.equal(says('a part of a later server'), 'Looking through your music');
});

test('the time that is left, once it is known', () => {
  for (const [ms, read, toGo, words] of [
    [9000, 500, 1000, ''], [60000, 19, 1000, ''], [60000, 1000, 11500, 'about 12 minutes left'], [60000, 1000, 1000, 'less than a minute left'],
    [60000, 1000, 1001, 'about 2 minutes left'], [60000, 1000, 0, 'less than a minute left'], [60000, 100, 20000, 'about 3 hours left'],
  ]) assert.equal(S.left(ms, read, toGo), words, `${read} files in ${ms} ms, ${toGo} to go`);
});

test('its end', () => {
  assert.equal(S.over({ phase: 'idle', error: '' }, 1), 'Your music is up to date: 1 album');
  assert.equal(S.over({ phase: 'idle', error: '2 files could not be read' }, 90), 'The scan is done: 90 albums. Something could not be read: see Settings, Folders and scans');
  assert.equal(S.over({ phase: 'error', error: 'music folder not found: /music' }, 90), 'The scan broke off: music folder not found: /music');
  assert.equal(S.over({ phase: 'error' }, 90), 'The scan broke off: no reason was given');
});
