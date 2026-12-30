// Capital letters make no second artist, genre or tag in the demo either, as on the server (tests/test_one_case.py).
const test = require('node:test');
const assert = require('node:assert/strict');
const D = require('../demo/fake-data.js');
const { createFakeApi } = require('../demo/fake-api.js');

test('a tag typed with other capital letters is the one that is there', () => {
  const api = createFakeApi(D, null);
  const [a, b] = D.ALBUMS.map(x => x.id);
  const say = (id, tags) => api.handle('POST', `/api/albums/${id}/tags`, new URLSearchParams(), { tags }).body.tags;
  assert.deepEqual(say(a, ['Quiet Rain']), ['Quiet Rain']);
  assert.deepEqual(say(b, ['QUIET rain', 'Own']), ['Quiet Rain', 'Own']);
  assert.equal(api.handle('GET', '/api/tags', new URLSearchParams(), {}).body.find(t => t.tag === 'Quiet Rain').count, 2);
});
