// The tabs and the tags in an order of one's own (static/js/order.js): the rules of every client, and a move among those that are seen.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const page = vm.createContext({ document: { getElementById: () => null } });
vm.runInContext(fs.readFileSync(path.join(__dirname, '../static/js/order.js'), 'utf8'), page);
const Order = vm.runInContext('Order', page);
const cases = JSON.parse(fs.readFileSync(path.join(__dirname, '../server-kotlin/shared/cases/order.json'), 'utf8'));

test('what came or went since: the cases', () => {
  for (const c of cases.tabs) assert.equal(Order.tabsLike(c.own, c.usual).join(), c.shown.join(), c.name);
  for (const c of cases.tags) assert.equal(Order.tagsLike(c.own, c.usual).join(), c.shown.join(), c.name);
});

test('a move: one that is not seen keeps its place behind its neighbour', () => {
  const all = ['albums', 'playlists', 'podcasts', 'artists', 'genres'], seen = all.filter(t => t !== 'podcasts');
  const moved = (key, to) => Order.moved(all, seen, key, to).join(' ');
  assert.equal(moved('genres', 0), 'genres albums playlists podcasts artists');
  assert.equal(moved('albums', 3), 'playlists podcasts artists genres albums');
  assert.equal(moved('artists', 1), 'albums artists playlists podcasts genres');
  assert.equal(moved('playlists', 2), 'albums podcasts artists playlists genres');
  for (const key of seen) for (let to = 0; to < seen.length; to++) {
    const now = Order.moved(all, seen, key, to);
    assert.equal(now.length, 5);
    assert.equal(now.filter(t => seen.includes(t)).indexOf(key), to, `${key} to ${to}`);
  }
});
