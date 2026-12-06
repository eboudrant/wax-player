// The demo site's fake API (demo/fake-api.js): run with `node --test tests/demo.test.js` (CI: JavaScript job).
const test = require('node:test');
const assert = require('node:assert/strict');
const D = require('../demo/fake-data.js');
const { createFakeApi } = require('../demo/fake-api.js');

function setup() {
  let t = 1_000_000;
  const clock = { advance: s => { t += s * 1000; } };
  const api = createFakeApi(D, null, () => t);
  const get = (p, q = '') => api.handle('GET', p, new URLSearchParams(q)).body;
  const post = (p, b = {}) => api.handle('POST', p, new URLSearchParams(), b);
  return { api, clock, get, post };
}

test('playing an album moves the clock and goes on to the next track, gapless', () => {
  const { clock, get, post } = setup();
  const s = post('/api/player/play', { album_id: 2, index: 0 }).body;
  assert.equal(s.playing, true);
  assert.equal(s.track.album_id, 2);
  assert.equal(s.queue_length, 6);
  clock.advance(s.track.duration + 5);
  const after = get('/api/player');
  assert.equal(after.index, 1);
  assert.equal(after.position, 5);
  assert.equal(get('/api/albums/2').tracks[0].plays, 1, 'a finished track counts as a play');
});

test('pause keeps the position, the end of the queue stops', () => {
  const { clock, get, post } = setup();
  post('/api/player/play', { track_ids: [101], index: 0 });
  clock.advance(30);
  post('/api/player/pause');
  clock.advance(100);
  assert.equal(get('/api/player').position, 30);
  post('/api/player/resume');
  clock.advance(1000);
  const s = get('/api/player');
  assert.equal(s.playing, false);
  assert.equal(s.track, null);
});

test('queue edits: add next, move, remove, the playing track is protected', () => {
  const { get, post } = setup();
  post('/api/player/play', { album_id: 1, index: 0 });
  post('/api/player/queue/add', { track_ids: [201], where: 'next' });
  let q = get('/api/player/queue');
  assert.equal(q.items[1].id, 201);
  post('/api/player/queue/move', { pos: 1, to: 6 });
  assert.equal(get('/api/player/queue').items[6].id, 201);
  assert.equal(post('/api/player/queue/remove', { pos: 0 }).status, 409);
  post('/api/player/queue/clear');
  q = get('/api/player/queue');
  assert.equal(q.items.length, 1);
});

test('likes, tags, device limit and the saved state', () => {
  const { api, get, post } = setup();
  post('/api/like', { kind: 'album', id: 3, liked: true });
  post('/api/albums/3/tags', { tags: [' night  drive ', 'Night Drive', 'late night'] });
  assert.deepEqual(get('/api/albums/3').tags, ['night drive', 'late night']);
  assert.equal(get('/api/tags')[0].tag, 'late night');
  post('/api/renderers/max_volume', { udn: 'uuid:fake-1', max_volume: 20 });
  post('/api/player/volume', { volume: 80 });
  assert.equal(get('/api/player').volume, 20);
  const again = createFakeApi(D, api.state());
  assert.equal(again.handle('GET', '/api/albums/3', new URLSearchParams()).body.liked, true, 'state survives a new worker');
  api.reset();
  assert.equal(get('/api/albums/3').liked, false);
});

test('track list sorts, pages and searches; unknown paths are 404', () => {
  const { get, api } = setup();
  const all = get('/api/tracks', 'sort=duration&desc=1&limit=5');
  assert.equal(all.total, 72);
  assert.equal(all.tracks.length, 5);
  assert.ok(all.tracks[0].duration >= all.tracks[4].duration);
  assert.ok(get('/api/search', 'q=paper boats').tracks.every(t => t.title.startsWith('Paper Boats')));
  assert.equal(api.handle('GET', '/api/nope', new URLSearchParams()).status, 404);
  assert.equal(api.handle('POST', '/api/libraries/add', new URLSearchParams(), { path: '/' }).status, 400);
});
