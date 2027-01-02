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

test('Play after the end: the queue from its start, or what was added since', () => {
  const { clock, get, post } = setup();
  post('/api/player/play', { album_id: 1, index: 0 });
  clock.advance(100000);
  const end = get('/api/player');
  assert.deepEqual([end.playing, end.has_next, end.index], [false, false, end.queue_length - 1]);
  assert.equal(post('/api/player/resume').body.index, 0);
  clock.advance(100000);
  get('/api/player');
  post('/api/player/queue/add', { track_ids: [201], where: 'end' });
  assert.equal(post('/api/player/resume').body.index, end.queue_length);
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
  // with its number, a line is found wherever it is by now
  const last = get('/api/player/queue').items.at(-1);
  post('/api/player/queue/move', { pos: 3, to: 2, entry: last.entry });
  assert.equal(get('/api/player/queue').items.at(-2).entry, last.entry);
  post('/api/player/queue/remove', { pos: 1, entry: last.entry });
  assert.ok(!get('/api/player/queue').items.some(i => i.entry === last.entry));
  assert.equal(post('/api/player/queue/remove', { pos: 1, entry: last.entry }).status, 409);
  const [first, second, third] = get('/api/player/queue').items;
  post('/api/player/queue/remove', { pos: 1 });  // elsewhere
  post('/api/player/queue/move', { pos: 2, to: 1, entry: third.entry });
  assert.deepEqual(get('/api/player/queue').items.slice(0, 2).map(i => i.entry), [first.entry, third.entry], 'not past the one that plays');
  assert.notEqual(second.entry, third.entry);
  assert.equal(post('/api/player/queue/move', { pos: 1, to: 2, entry: first.entry }).status, 409);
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
  const added = get('/api/tracks', 'limit=72').tracks.map(t => t.added);
  assert.deepEqual(added, [...added].sort((x, y) => y - x), 'no sort asked for: the newest first, as the server');
  assert.ok(get('/api/search', 'q=paper boats').tracks.every(t => t.title.startsWith('Paper Boats')));
  assert.equal(api.handle('GET', '/api/nope', new URLSearchParams()).status, 404);
  assert.equal(api.handle('POST', '/api/libraries/add', new URLSearchParams(), { path: '/' }).status, 400);
});

/** The demo site as a visitor has it: its own albums. */
function visit(saved = null) {
  const { createDemoData } = require('../demo/demo-data.js');
  const data = createDemoData(require('../demo/demo-albums.js'), D);
  let t = 1_000_000;
  const api = createFakeApi(data, saved, () => t);
  return { data, api, get: (p, q = '') => api.handle('GET', p, new URLSearchParams(q)).body, post: (p, b = {}) => api.handle('POST', p, new URLSearchParams(), b),
    advance: s => { t += s * 1000; } };
}

test('the demo collection: invented albums, each with a cover of its own, the same for every visitor', () => {
  const { data, get } = visit(), again = visit().data;
  assert.deepEqual(data.ALBUMS, again.ALBUMS, 'seeded: every visitor gets the same library');
  assert.deepEqual([data.ALBUMS.length, new Set(data.ALBUMS.map(a => a.title)).size, new Set(data.ALBUMS.map(a => a.artist)).size], [60, 60, 20]);
  const tracks = data.ALBUMS.flatMap(a => data.tracksFor(a));
  assert.equal(new Set(tracks.map(t => t.title)).size, tracks.length);
  assert.ok(tracks.every(t => t.duration >= 118 && t.duration < 360));
  assert.equal(data.LIBRARY_STATS.totals.tracks, tracks.length);
  assert.ok(data.ALBUMS.slice(1).every((a, i) => a.artist !== data.ALBUMS[i].artist), 'neighbours on the wall differ');
  const covers = data.ALBUMS.map(a => data.coverSvg(a.art_hash));
  assert.equal(new Set(covers).size, 60);
  assert.ok(covers.every(c => c.startsWith('<svg') && !/NaN|undefined/.test(c)));
  for (const id of [1, 60]) {
    const { info } = get(`/api/albums/${id}`);
    assert.match(info.lead, /does not exist/);
    assert.deepEqual(info.links, []);
  }
  assert.equal(get('/api/player/queue').items[0].album_id, 1);
});

test('the demo begins in Wax, the invented data of the page tests does not', () => {
  const { api, get, post } = visit();
  assert.deepEqual([get('/api/status').theme, get('/api/status').cover_colors], ['wax', 'off']);
  post('/api/settings/theme', { theme: 'pixel' });
  assert.equal(visit(api.state()).get('/api/status').theme, 'pixel');
  const kept = visit({ theme: 'pixel' });  // what sw.js keeps of a visit before the albums changed
  assert.deepEqual([kept.get('/api/status').theme, kept.get('/api/player/queue').items.length], ['pixel', visit().get('/api/player/queue').items.length]);
  assert.equal(setup().get('/api/status').theme, 'black-hifi');
});

test('Play on the queue that waits at the first visit: it is a listen in the history, and Play again changes nothing', () => {
  const { get, post, advance } = visit();
  post('/api/player/resume');
  advance(20);
  post('/api/player/resume');
  assert.equal(get('/api/history', 'limit=1').items[0].outcome, 'playing');
  const at = get('/api/player').position;
  advance(5);
  assert.equal(get('/api/player').position, at + 5);
});

test('history: listens with their outcome, Back into the history, resume, size limit', () => {
  const { clock, get, post } = setup();
  post('/api/player/play', { album_id: 2, index: 0 });
  clock.advance(30);
  post('/api/player/next');  // skipped at 0:30
  clock.advance(100);
  post('/api/player/stop');  // stopped at 1:40
  const h = get('/api/history', 'limit=5').items;
  assert.deepEqual(h.slice(0, 2).map(x => [x.outcome, x.position]), [['stopped', 100], ['skipped', 30]]);
  assert.equal(h[0].track_id, 202);
  // resume continues where it stopped
  post('/api/player/resume');
  assert.equal(get('/api/player').position, 100);
  // a new queue, then Back walks into the history
  post('/api/player/play', { track_ids: [501], index: 0 });
  const back1 = post('/api/player/previous').body;
  assert.equal(back1.track.id, 202, 'the last listen before this one');
  const back2 = post('/api/player/previous').body;
  assert.notEqual(back2.track.id, 202, 'one further back');
  assert.equal(post('/api/player/next').body.track.id, 202, 'Forward comes back');
  // play from the history, resuming
  const stopped = get('/api/history', 'limit=50').items.find(x => x.outcome === 'stopped' && x.position === 100);
  const s = post(`/api/history/${stopped.id}/play`, { resume: true }).body;
  assert.equal(s.track.id, 202);
  assert.equal(s.position, 100);
  // album page: time listened per track and album
  const album = get('/api/albums/2');
  assert.ok(album.listened > 0 && album.tracks.some(t => t.listened > 0));
  // size limit
  const before = get('/api/history/usage').listens;
  const u = post('/api/history/limit', { mb: 10 }).body;
  assert.equal(u.limit_mb, 10);
  assert.ok(u.listens <= before);
  assert.equal(post('/api/history/limit', { mb: 7 }).status, 400);
});

test('listening stats: an album played to the end, in the listener\'s time zone', () => {
  const { clock, get, post } = setup();
  const before = get('/api/stats/listening', 'tz=-480&days=7');
  const s = post('/api/player/play', { album_id: 2, index: 0 }).body;
  const total = get('/api/albums/2').tracks.reduce((n, t) => n + t.duration, 0);
  clock.advance(total + 10);
  post('/api/player/stop');
  const st = get('/api/stats/listening', 'tz=-480&days=7');
  assert.equal(st.full_albums, 1);
  assert.equal(st.top_full_albums[0].id, 2);
  assert.equal(st.outcomes.finished - before.outcomes.finished, 6);
  assert.equal(st.heatmap.flat().reduce((n, v) => n + v, 0), st.totals.seconds);
  assert.equal(st.per_day.reduce((n, d) => n + d.seconds, 0), st.totals.seconds);
  assert.ok(s.track);
});

test('listening stats: summer has its own time', () => {
  const at = Date.UTC(2026, 5, 30, 22, 30) / 1000;  // 1 July, 00:30 in Paris
  const api = createFakeApi({ ...D, HISTORY: [[101, at + 180, 'finished']] }, null, () => Date.UTC(2026, 11, 2));
  const ask = q => api.handle('GET', '/api/stats/listening', new URLSearchParams(q)).body;
  const st = ask('zone=Europe/Paris&tz=60');
  assert.equal(st.per_day[0].day, '2026-07-01');
  assert.ok(st.heatmap[2][0] > 0);
  assert.equal(st.tz, 60);
  assert.equal(ask('zone=Mars/Olympus&tz=60').per_day[0].day, '2026-06-30', 'no such zone: the minutes');
});

test('the worker draws the covers, and there is no music to fetch', async () => {
  const vm = require('node:vm'), fs = require('node:fs'), path = require('node:path');
  const heard = {}, self = { registration: { scope: 'https://demo.test/site/' }, location: { origin: 'https://demo.test' }, addEventListener: (n, f) => { heard[n] = f; } };
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../demo/sw.js'), 'utf8'), {
    self, importScripts: () => {}, WaxDemoAlbums: require('../demo/demo-albums.js'), WaxFakeData: D, WaxDemoData: require('../demo/demo-data.js'), WaxFakeApi: { createFakeApi }, URL, Response, console,
    caches: { open: async () => { throw new Error('none'); } }, fetch: async () => assert.fail('nothing to ask'),
  });
  const ask = address => {
    let answer = null;
    heard.fetch({ request: { url: `https://demo.test${address}`, method: 'GET', mode: 'no-cors', headers: new Headers() }, respondWith: r => { answer = r; } });
    return answer;
  };
  const cover = await ask('/art/demo5-300.jpg');
  assert.equal(cover.headers.get('Content-Type'), 'image/svg+xml');
  assert.match(await cover.text(), /^<svg/);
  assert.equal(ask('/media/1001.flac'), null);
});

test('who comes back after the albums changed keeps the theme they chose', async () => {
  const vm = require('node:vm'), fs = require('node:fs'), path = require('node:path');
  const themeAfter = async saved => {
    const heard = {}, self = { registration: { scope: 'https://demo.test/' }, location: { origin: 'https://demo.test' }, addEventListener: (n, f) => { heard[n] = f; } };
    vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../demo/sw.js'), 'utf8'), {
      self, importScripts: () => {}, WaxDemoAlbums: require('../demo/demo-albums.js'), WaxFakeData: D, WaxDemoData: require('../demo/demo-data.js'), WaxFakeApi: { createFakeApi },
      URL, Response, console, setTimeout, clearTimeout, caches: { open: async () => ({ match: async () => Response.json(saved), put: async () => {} }) },
    });
    let answer;
    heard.fetch({ request: { url: 'https://demo.test/api/status', method: 'GET', mode: 'cors', headers: new Headers() }, respondWith: r => { answer = r; } });
    return (await (await answer).json()).theme;
  };
  assert.equal(await themeAfter({ theme: 'black-hifi', dataset: 'albums-60-h3' }), 'black-hifi');
  assert.equal(await themeAfter({ theme: 'black-hifi', dataset: 'albums-150-h2' }), 'wax', 'nobody chose it then');
  assert.equal(await themeAfter({ theme: 'pixel', dataset: 'albums-150-h2' }), 'pixel');
});

test('the labels, each with its albums', () => {
  const { get } = visit();
  const all = get('/api/labels');
  assert.ok(all.length > 5);
  assert.ok(all.every(l => l.count === l.albums.length && l.count > 0));
  const one = all[0];
  assert.ok(get(`/api/albums/${one.albums[0]}`).labels.some(l => l.id === one.id && l.name === one.name));
  assert.deepEqual(get('/api/albums/4').labels, [], 'not every album has one');
});

test('a hidden label leaves the list, and comes back', () => {
  const { get, post } = visit();
  const [one, ...others] = get('/api/labels');
  assert.deepEqual(get('/api/labels/hidden'), []);
  assert.deepEqual(post('/api/labels/hidden', { id: one.id, hidden: true }).body, [one]);
  assert.deepEqual(get('/api/labels'), others);
  assert.ok(get(`/api/albums/${one.albums[0]}`).labels.some(l => l.id === one.id), 'an album still says it');
  assert.deepEqual(post('/api/labels/hidden', { id: one.id, hidden: false }).body, []);
  assert.deepEqual(get('/api/labels')[0], one);
});

test('the tabs and the tags in an order of one\'s own', () => {
  const { get, post } = visit();
  const { tabs, tags, changed } = get('/api/order');
  assert.deepEqual([tabs[0], changed], ['albums', []]);
  assert.deepEqual(tags, get('/api/tags').map(t => t.tag));
  const now = post('/api/order', { tabs: ['tracks', 'albums'], tags: [tags[1]] }).body;
  assert.deepEqual([now.tabs[0], now.tabs.length, now.tags[0], now.tags.length, now.changed], ['tracks', tabs.length, tags[1], tags.length, ['tabs', 'tags']]);
  assert.equal(post('/api/order', { tabs: ['nowhere'] }).status, 400);
  assert.deepEqual(post('/api/order', { tabs: [], tags: [] }).body, { tabs, tags, changed: [] });
});

test('radio: off at first, a station added, played beside the queue that waits, and removed', () => {
  const { get, post } = visit();
  assert.ok(!get('/api/status').radio);
  assert.equal(post('/api/player/play', { station: 1 }).status, 404);
  post('/api/settings/radio', { on: true });
  const { stations } = get('/api/radio');
  assert.deepEqual(stations.map(x => x.name), [...stations.map(x => x.name)].sort());
  assert.match(post('/api/radio/look', { link: 'https://radio.example/news' }).body.error, /web page/);
  const found = post('/api/radio/look', { link: 'http://radio.example/live.aac' }).body;
  const added = post('/api/radio/add', { found: found.found, name: 'My station' }).body;
  assert.equal(added.stations.find(x => x.id === added.id).address, 'https://radio.example/live.aac');
  post('/api/player/play', { album_id: get('/api/albums')[0].id });
  const before = get('/api/player');
  const on = post('/api/player/play', { station: added.id }).body;
  assert.deepEqual([on.playing, on.external, on.track, on.station.name, on.now.source, on.queue_length], [true, true, null, 'My station', 'Radio', before.queue_length]);
  const off = post('/api/player/pause').body;
  assert.deepEqual([off.playing, off.external, off.track.id, 'station' in off], [false, false, before.track.id, false]);
  post('/api/player/play', { station: added.id });
  assert.equal(post(`/api/radio/${added.id}/remove`).body.stations.some(x => x.id === added.id), false);
  assert.equal(get('/api/player').station, undefined);
  post('/api/settings/radio', { on: false });
  assert.ok(!get('/api/status').radio);
});

test('the history says on which device it was', () => {
  const { get, post, advance } = visit();
  const other = get('/api/renderers').renderers.find(r => !r.selected);
  post('/api/renderers/select', { udn: other.udn });
  post('/api/player/play', { album_id: 1, index: 0 });
  advance(60);
  post('/api/player/next');
  assert.equal(get('/api/history', 'limit=2').items[1].renderer, other.name);
});

test('listening stats of the demo collection: sessions, streak, skips', () => {
  const { createDemoData } = require('../demo/demo-data.js');
  const api = createFakeApi(createDemoData(require('../demo/demo-albums.js'), D), null);
  const st = api.handle('GET', '/api/stats/listening', new URLSearchParams(`tz=${-new Date().getTimezoneOffset()}`)).body;
  assert.ok(st.totals.listens >= 2600);
  assert.ok(st.streak.current >= 7, 'the last week every day');
  assert.ok(st.full_albums > 50);
  assert.ok(st.skip_rate > 0.03 && st.skip_rate < 0.2);
  assert.ok(st.genres.length > 5 && st.ages.length >= 3);
  const evening = st.heatmap.reduce((n, row) => n + row[21], 0), night = st.heatmap.reduce((n, row) => n + row[4], 0);
  assert.ok(evening > night * 5, 'listening hours: evenings more than 4 am');
});

test('incognito: nothing played is recorded, the track playing when it is turned off neither', () => {
  const { clock, get, post } = setup();
  const before = get('/api/history', 'limit=200').items.length;
  post('/api/player/play', { album_id: 2, index: 0 });
  clock.advance(30);
  assert.equal(post('/api/player/incognito', { on: true }).body.incognito, true);
  clock.advance(get('/api/albums/2').tracks[0].duration);  // Song 1 ends, Song 2 plays
  post('/api/player/incognito', { on: false });
  clock.advance(get('/api/albums/2').tracks[1].duration + 20);  // Song 2 ends, Song 3 plays 20 s
  post('/api/player/stop');
  const items = get('/api/history', 'limit=200').items;
  assert.equal(items.length - before, 2, 'Song 1 up to incognito, then Song 3');
  assert.deepEqual([items[1].position, items[1].outcome], [30, 'stopped']);
  assert.equal(get('/api/albums/2').tracks[1].plays, 0);
});

test('admins: the first profile may be one no longer, one always stays', () => {
  const { get, post } = setup();
  assert.equal(post('/api/profiles/main', { admin: false }).status, 409);
  const sam = post('/api/profiles', { name: 'Sam', admin: true }).body.made;
  assert.equal(post('/api/profiles/main', { admin: false }).status, 200);
  assert.deepEqual(get('/api/status').profiles.map(p => p.admin), [false, true]);
  post('/api/profiles/main', { name: 'Kim' });
  assert.deepEqual(get('/api/status').profiles.map(p => p.admin), [false, true], 'another name changes nothing of it');
  assert.equal(post(`/api/profiles/${sam}`, { admin: false }).status, 409);
  assert.equal(post('/api/profiles/order', { ids: [sam] }).status, 409);
  assert.deepEqual(post('/api/profiles/order', { ids: [sam, 'main'] }).body.profiles.map(p => [p.name, p.place]), [['Kim', 2], ['Sam', 1]]);
  post('/api/profiles/main', { name: 'Robin' });
  assert.deepEqual(get('/api/status').profiles.map(p => [p.name, p.place]), [['Robin', 2], ['Sam', 1]], 'another name keeps its place');
  post('/api/profiles/order', { ids: ['main', sam] });
  assert.equal(post(`/api/profiles/${sam}/remove`).status, 409);
  assert.equal(post('/api/admin/pin', { pin: '4821' }).status, 403);
});

test('profiles: likes, plays, history and theme apart, a track counts for who queued it', () => {
  const { api, clock, get, post } = setup();
  assert.deepEqual(get('/api/status').profiles, [{ id: 'main', name: 'Me', color: 'sand', admin: true, place: 0 }]);
  const sam = post('/api/profiles', { name: 'Sam' }).body.made;
  const as = (method, path, body = {}, q = '') => api.handle(method, path, new URLSearchParams(`profile=${sam}&${q}`), body).body;
  const liked = get('/api/albums/2').liked;
  as('POST', '/api/like', { kind: 'album', id: 2, liked: !liked });
  assert.deepEqual([get('/api/albums/2').liked, as('GET', '/api/albums/2').liked], [liked, !liked && true]);
  const mine = get('/api/history', 'limit=200').items.length;
  assert.equal(as('GET', '/api/history').items.length, 0);
  as('POST', '/api/player/play', { album_id: 2, index: 0 });
  post('/api/player/queue/add', { track_ids: [101], where: 'next' });
  assert.deepEqual(get('/api/player/queue').items.slice(0, 3).map(i => i.by), [sam, 'main', sam]);
  clock.advance(get('/api/albums/2').tracks[0].duration + 100);  // Song 1, then a part of the other one's
  as('POST', '/api/player/stop');
  assert.equal(as('GET', '/api/history').items.length, 1);
  assert.equal(get('/api/history', 'limit=200').items.length, mine + 1);
  assert.deepEqual([get('/api/albums/2').tracks[0].plays, as('GET', '/api/albums/2').tracks[0].plays], [0, 1]);
  as('POST', '/api/player/resume');  // the music was over: from here on it is Sam's
  assert.deepEqual(get('/api/player/queue').items.slice(0, 3).map(i => i.by), [sam, sam, sam]);
  const owners = () => get('/api/player/queue').items.slice(0, 4).map(i => i.by);
  post('/api/player/play', { album_id: 2, index: 0 });
  as('POST', '/api/player/next');  // while it plays: one person queued it all
  assert.deepEqual(owners(), ['main', sam, sam, sam]);
  post('/api/player/play', { album_id: 2, index: 0 });
  as('POST', '/api/player/queue/add', { track_ids: [101], where: 'next' });
  as('POST', '/api/player/queue/jump', { pos: 2 });
  assert.deepEqual(owners(), ['main', sam, 'main', 'main'], 'several did: each keeps their own');
  const over = () => { post('/api/player/play', { album_id: 2, index: 1 }); post('/api/player/stop'); };
  over();
  as('POST', '/api/player/next');  // the music was over here too, whatever the button
  assert.deepEqual(owners(), ['main', 'main', sam, sam]);
  over();
  as('POST', '/api/player/previous');
  assert.deepEqual(owners(), [sam, sam, sam, sam]);
  over();
  post('/api/player/repeat', { mode: 'all' });
  as('POST', '/api/player/next');
  assert.deepEqual(owners(), [sam, sam, sam, sam], 'it repeats: all of it comes again');
  post('/api/player/repeat', { mode: 'off' });
  over();
  as('POST', `/api/history/${as('GET', '/api/history').items[0].id}/play`);
  assert.deepEqual(owners(), ['main', 'main', sam, sam]);
  as('POST', '/api/settings/theme', { theme: 'pixel' });
  assert.deepEqual([get('/api/status').theme, as('GET', '/api/status').theme], ['black-hifi', 'pixel']);
  assert.equal(post(`/api/profiles/${sam}/remove`).status, 409, 'it has a history');
  assert.equal(post('/api/profiles', { name: 'sam' }).status, 409);
  const kim = post('/api/profiles', { name: 'Kim' }).body.made;
  assert.deepEqual(post(`/api/profiles/${kim}/remove`).body.profiles.map(p => p.name), ['Me', 'Sam']);
});

test('playing in this browser is explained, not faked (the demo has no music files)', () => {
  const { post } = setup();
  const r = post('/api/browser/select', { client: 'demo-browser-1', tab: 't', name: 'Chrome on Mac' });
  assert.equal(r.status, 400);
  assert.match(r.body.error, /no music files/);
  assert.deepEqual(post('/api/browser/sync', {}).body, { active: false });
  assert.equal(post('/api/browser/bye', {}).status, 200);
});

test('the queue and what plays move with the device', () => {
  const { get, post } = setup();
  post('/api/player/play', { album_id: 2, index: 1 });
  const other = get('/api/renderers').renderers.find(r => !r.selected);
  const s = post('/api/renderers/select', { udn: other.udn }).body;
  assert.equal(s.renderer.udn, other.udn);
  assert.equal(s.index, 1);
  assert.ok(s.queue_length > 1);
  assert.equal(s.playing, true);
});

test('a queue per device: a paused queue stays, music that plays goes along; shared mode moves it always', () => {
  const { get, post } = setup();
  assert.equal(get('/api/renderers').queue_mode, 'device');
  assert.deepEqual(post('/api/settings/queue_mode', { mode: 'auto' }).body, { queue_mode: 'device', queue_auto: true });
  assert.deepEqual([get('/api/playing').queue_auto, get('/api/playing').devices[0].udn], [true, get('/api/renderers').selected]);
  post('/api/settings/queue_mode', { mode: 'device' });
  post('/api/player/play', { album_id: 2, index: 0 });
  post('/api/player/pause');
  const queued = get('/api/player').queue_length;
  let s = post('/api/renderers/select', { udn: 'uuid:fake-2' }).body;
  assert.equal(s.zone, 'uuid:fake-2');
  assert.equal(s.queue_length, 0, 'the Studio has its own queue');
  s = post('/api/renderers/select', { udn: 'uuid:fake-1' }).body;
  assert.equal(s.queue_length, queued, 'the paused queue waited on the Living Room');
  post('/api/player/resume');
  s = post('/api/renderers/select', { udn: 'uuid:fake-2' }).body;
  assert.equal(s.queue_length, queued, 'playing: it came along');
  assert.equal(post('/api/settings/queue_mode', { mode: 'nope' }).status, 400);
  assert.equal(post('/api/settings/queue_mode', { mode: 'shared' }).body.queue_mode, 'shared');
  post('/api/player/pause');
  s = post('/api/renderers/select', { udn: 'uuid:fake-1' }).body;
  assert.equal(s.queue_length, queued, 'shared: paused, it moves too');
});

test('VU meter levels in the server format: 4 bytes a frame, 20 a second, every track', () => {
  const { get, api } = setup();
  const t = get('/api/albums/2').tracks[0];
  const m = get(`/api/tracks/${t.id}/meters`);
  assert.equal(m.rate, 20);
  assert.equal(m.frames, Math.round(t.duration * 20));
  const bytes = Buffer.from(m.levels, 'base64');
  assert.equal(bytes.length, m.frames * 4);
  const mid = Math.floor(m.frames / 2) * 4;
  const db = b => b / 4 - 60;
  assert.ok(db(bytes[mid]) > -40 && db(bytes[mid]) < 0, 'a level a needle shows');
  assert.ok(bytes[mid + 2] >= bytes[mid], 'the peak is above the RMS');
  assert.equal(api.handle('GET', '/api/tracks/999999/meters', new URLSearchParams()).status, 404);
});

test('VU meters: precise position, the volume in dB, settings per device, never the volume', () => {
  const { clock, get, post } = setup();
  post('/api/player/play', { album_id: 2, index: 0 });
  clock.advance(12.25);
  const s = get('/api/player');
  assert.equal(s.clock.position, 12.25, 'the demo is its own clock: exact');
  assert.equal(s.server_time, s.clock.at);
  clock.advance(10);  // the page counts on from the last answer, in seconds
  const later = get('/api/player');
  assert.ok(Math.abs(later.clock.at - s.clock.at - 10) < 1e-6 && Math.abs(later.server_time - s.server_time - 10) < 1e-6, 'its clock goes at the speed of the music');
  assert.equal(later.clock.position, 22.25);
  assert.equal(s.volume_db, Math.round(20 * Math.log10(s.volume / 100) * 10) / 10);
  assert.deepEqual(s.meters, { delay_ms: 0, power_w: 150, sensitivity: 100 }, 'nothing about the volume: the needles show the music\'s own level');
  post('/api/player/volume', { volume: 10 });
  assert.deepEqual(get('/api/player').meters, s.meters, 'a quieter volume changes nothing for the meters');
  const r = post('/api/renderers/meters', { udn: s.renderer.udn, delay_ms: 120, follow_volume: false }).body;
  const m = r.renderers.find(d => d.udn === s.renderer.udn).meters;
  assert.deepEqual(m, { delay_ms: 120, power_w: 150, sensitivity: 100 }, 'follow_volume, of older pages, is ignored');
  assert.equal(post('/api/renderers/meters', { udn: s.renderer.udn, delay_ms: 9999 }).status, 400);
  post('/api/player/pause');
  assert.equal(get('/api/player').clock, null, 'paused: no clock');
});

test('volume levelling: a setting per device, the album gain in the state', () => {
  const { get, post } = setup();
  post('/api/player/play', { album_id: 2, index: 0 });
  assert.deepEqual(get('/api/player').levelling, { on: false, gain_db: null, status: 'off' });
  const udn = get('/api/player').renderer.udn;
  const r = post('/api/renderers/levelling', { udn, on: true }).body;
  assert.equal(r.renderers.find(d => d.udn === udn).levelling, true);
  const lev = get('/api/player').levelling;
  assert.equal(lev.on, true);
  assert.equal(lev.status, 'ready');
  assert.ok(lev.gain_db >= -4.5 && lev.gain_db <= 3.5);
});

test('duplicate albums: an error and warnings, a copy to keep in each group', () => {
  const api = createFakeApi({ ...D, HISTORY: [] }, null, () => D.NOW * 1000);
  const r = api.handle('GET', '/api/library/duplicates', new URLSearchParams());
  assert.equal(r.status, 200);
  assert.equal(r.body.errors, 1);
  assert.equal(r.body.warnings, 2);
  assert.deepEqual(r.body.groups.map(g => g.level), ['error', 'warning', 'warning']);
  for (const g of r.body.groups) assert.equal(g.albums.filter(a => a.keep).length, 1);
});

test('fixing duplicates (pretended): one copy with its title, several with REMOVE n, then the trash is emptied', () => {
  const api = createFakeApi({ ...D, HISTORY: [] }, null, () => D.NOW * 1000);
  const get = p => api.handle('GET', p, new URLSearchParams()).body;
  const post = (p, b) => api.handle('POST', p, new URLSearchParams(), b);
  const [, g1, g2] = get('/api/library/duplicates').groups;
  const pair = g => ({ album_id: g.albums.find(a => !a.keep).id, keep_id: g.albums.find(a => a.keep).id });
  assert.equal(post('/api/library/remove', { ...pair(g1), confirm: 'wrong' }).status, 400);
  const err = get('/api/library/duplicates').groups[0];
  assert.equal(err.kind, 'split', 'the error explains itself');
  assert.equal(post('/api/library/remove', { album_id: err.albums[1].id, keep_id: err.albums[0].id, confirm: err.albums[1].title }).status, 409, 'a split album is retagged, not removed');
  assert.equal(post('/api/library/remove', { album_id: pair(g1).keep_id, keep_id: pair(g1).keep_id, confirm: g1.title }).status, 409, 'never the copy kept');
  assert.equal(post('/api/library/remove', { ...pair(g1), confirm: g1.title }).status, 200);
  const plan = post('/api/library/remove/batch/plan', { items: [pair(g2)] }).body;
  assert.equal(plan.confirm, 'REMOVE 1');
  assert.equal(post('/api/library/remove/batch', { items: [pair(g2)], confirm: 'remove 1' }).status, 400);
  assert.equal(post('/api/library/remove/batch', { items: [pair(g2)], confirm: 'REMOVE 1' }).status, 200);
  assert.equal(get('/api/library/duplicates').warnings, 0);
  assert.ok(get('/api/library/trash').trash_files > 0);
  assert.equal(post('/api/library/trash/empty', { confirm: 'delete' }).status, 400);
  assert.equal(post('/api/library/trash/empty', { confirm: 'DELETE' }).status, 200);
  assert.equal(get('/api/library/trash').trash_files, 0);
});

test('the theme: one for the app; a rated power per device for the blue meters', () => {
  const api = createFakeApi({ ...D, HISTORY: [] }, null, () => D.NOW * 1000);
  const post = (p, b) => api.handle('POST', p, new URLSearchParams(), b);
  const get = p => api.handle('GET', p, new URLSearchParams()).body;
  const udn = get('/api/renderers').renderers[0].udn;
  assert.equal(get('/api/status').theme, 'black-hifi');
  const mine = () => get('/api/renderers').renderers.map(d => d.meters);
  const before = mine();
  assert.equal(post('/api/settings/theme', { meters: 'light' }).body.meters, 'light');
  assert.deepEqual(mine(), before, 'the look of the meters is no setting of a device');
  assert.equal(typeof before[0].delay_ms, 'number');
  post('/api/settings/theme', { meters: 'dark' });
  assert.equal(post('/api/settings/theme', { theme: 'warm' }).status, 400, 'gone');
  assert.equal(post('/api/settings/theme', { theme: 'gold' }).status, 400);
  assert.equal(post('/api/settings/theme', { theme: 'blue-glow' }).status, 200);
  assert.equal(get('/api/status').theme, 'blue-glow');
  assert.equal(post('/api/settings/theme', { theme: 'pixel' }).status, 200);
  assert.equal(get('/api/status').theme, 'pixel');
  assert.equal(get('/api/status').meters, 'dark', 'the meters of a theme with two start dark');
  assert.equal(post('/api/settings/theme', { meters: 'light' }).status, 200);
  assert.deepEqual([get('/api/status').theme, get('/api/status').meters], ['pixel', 'light'], 'the look alone, the theme kept');
  assert.equal(post('/api/settings/theme', { theme: 'graphite', meters: 'grey' }).status, 400);
  assert.equal(get('/api/status').theme, 'pixel', 'nothing saved when one of them is wrong');
  for (const theme of ['silver-hifi', 'black-hifi', 'graphite', 'pixel']) assert.equal(post('/api/settings/theme', { theme }).status, 200, theme);
  assert.equal(post('/api/renderers/meters', { udn, power_w: 200 }).status, 200);
  const m = get('/api/player').meters;
  assert.equal(m.power_w, 200);
  assert.equal(m.theme, undefined, 'the look of the meters is the theme');
  assert.equal(post('/api/renderers/meters', { udn, sensitivity: 80 }).status, 200);
  assert.deepEqual([get('/api/player').meters.sensitivity, get('/api/player').meters.power_w], [80, 200], 'how far the needles go, the rest kept');
  assert.equal(post('/api/renderers/meters', { udn, sensitivity: 40 }).status, 400);
});

test('repeat and shuffle: the end of the queue stops, repeat all starts over, repeat one again, shuffle keeps the track', () => {
  const { clock, get, post } = setup();
  let s = post('/api/player/play', { album_id: 2, index: 5 }).body;  // the last track
  assert.deepEqual([s.repeat, s.shuffle], ['off', false]);
  assert.equal(s.has_next, false);
  s = post('/api/player/repeat', { mode: 'all' }).body;
  assert.equal(s.repeat, 'all');
  assert.equal(s.has_next, true);
  clock.advance(s.track.duration + 2);
  assert.equal(get('/api/player').index, 0, 'repeat all: the first track again');
  post('/api/player/repeat', { mode: 'one' });
  const t = get('/api/player').track.id;
  clock.advance(get('/api/player').track.duration + 2);
  assert.equal(get('/api/player').track.id, t, 'repeat one: the same track');
  assert.equal(post('/api/player/repeat', { mode: 'twice' }).status, 409);
  s = post('/api/player/shuffle', { on: true }).body;
  assert.equal(s.shuffle, true);
  assert.equal(s.track.id, t, 'the track playing goes on');
  s = post('/api/player/shuffle', { on: false }).body;
  assert.deepEqual(get('/api/player/queue').items.map(i => i.id), D.tracksFor(D.ALBUMS[1]).map(x => x.id), 'the order back');
  post('/api/player/repeat', { mode: 'off' });
  post('/api/player/play', { album_id: 2, index: 5 });
  clock.advance(10000);
  assert.equal(get('/api/player').playing, false, 'repeat off: the end of the queue stops');
});

test('backups (pretended): settings, back up now, keep the last ones, a restore refused', () => {
  const { get, post } = setup();
  const b = get('/api/backup');
  assert.equal(b.settings.keep, 30);
  assert.ok(b.backups.length > 0 && b.status.last_ok);
  post('/api/backup/settings', { keep: 5 });
  for (let i = 0; i < 6; i++) post('/api/backup/now', {});
  assert.equal(get('/api/backup').backups.length, 5, 'the last 5 kept');
  assert.equal(post('/api/backup/restore', { name: b.backups[0].name, confirm: 'RESTORE' }).status, 409);
});

test('Discogs: links on the albums, no token in the demo', () => {
  const { get, post } = setup();
  assert.match(get('/api/albums/1').discogs_url, /^https:\/\/www\.discogs\.com\/master\/\d+$/);
  assert.equal(get('/api/discogs').configured, false);
  assert.equal(post('/api/discogs/token', { token: 'x' }).status, 409);
  assert.deepEqual(get('/api/update/notes'), { releases: [] });  // the site's build gives it the real ones
  assert.equal(get('/api/update').release, false);  // the demo is no release: no card, no update
  assert.equal(post('/api/update', { version: '9.9.9', confirm: '9.9.9' }).status, 409);
});

test('sets: a likely set grouped, played, found by a disc, changed, taken apart and brought back', () => {
  const { get, post } = setup();
  assert.equal(get('/api/albums/9').set_hint.count, 2);
  const [likely] = get('/api/sets/suggestions');
  assert.deepEqual(likely.discs.map(d => d.name), ['Paper Lanterns', 'Slow Weather']);
  const draft = get('/api/sets/draft', 'albums=9');
  const before = get('/api/albums');
  const id = post('/api/sets', draft).body.album;
  const list = get('/api/albums');
  assert.equal(list.length, before.length - 1);
  const card = list.find(a => a.id === id);
  assert.deepEqual([card.title, card.set, card.discs, card.track_count], ['Tides', true, 2, 12]);
  assert.deepEqual(card.disc_names, [[1, 'Paper Lanterns'], [2, 'Slow Weather']]);
  assert.deepEqual(card.tags, ['late night', 'own on vinyl'], 'the tags of its discs');
  const page = get(`/api/albums/${id}`);
  assert.deepEqual([...new Set(page.tracks.map(t => `${t.disc_no} ${t.disc_title}`))], ['1 Paper Lanterns', '2 Slow Weather']);
  assert.equal(get('/api/albums/9').id, id, 'a link to a disc opens its set');
  assert.deepEqual(get('/api/sets/suggestions'), []);

  assert.equal(post('/api/player/play', { album_id: id, index: 6 }).body.queue_length, 12);
  assert.equal(get('/api/player').track.album, 'Tides');
  assert.deepEqual([get('/api/player/queue').items[6].disc_no, get('/api/player/queue').items[6].disc_name], [2, 'Slow Weather']);

  post(`/api/albums/${id}/tags`, { tags: [...card.tags, 'box'] });
  const edit = get('/api/sets/draft', `albums=${id},3`);
  assert.equal(edit.discs.length, 3, 'an album selected with a set joins it');
  assert.equal(post(`/api/sets/${edit.set}`, { ...edit, title: 'High Tides', discs: edit.discs.slice(0, 2).reverse() }).body.album, id);
  assert.equal(get(`/api/albums/${id}`).tracks[0].disc_title, 'Slow Weather');

  assert.deepEqual(post(`/api/sets/${edit.set}/ungroup`).body.albums, [9, 1]);
  assert.equal(get('/api/albums').length, before.length);
  assert.deepEqual(get('/api/albums/9').tags, ['box'], 'what was added to the set goes to its discs');
  assert.equal(post(`/api/sets/${edit.set}/restore`).body.album, id);
  assert.equal(get(`/api/albums/${id}`).title, 'High Tides');
});

test('sets: made one disc, its order changed, discs again', () => {
  const { get, post } = setup();
  const draft = get('/api/sets/draft', 'albums=9');
  assert.deepEqual([draft.merged, draft.order_from, draft.tracks.length, draft.tracks[7].number], [false, 'albums', 12, 8]);
  const order = [...draft.tracks].reverse().map(t => ({ id: t.id }));
  const id = post('/api/sets', { ...draft, merged: true, tracks: order }).body.album;
  const page = get(`/api/albums/${id}`);
  assert.deepEqual([page.merged, page.discs, page.tracks.map(t => t.id)], [true, 1, order.map(t => t.id)]);
  assert.deepEqual(page.tracks.map(t => [t.disc_no, t.track_no, t.disc_title]), order.map((t, i) => [0, i + 1, 'Tides']));
  post('/api/player/play', { album_id: id, index: 0 });
  assert.equal(get('/api/player').track.id, order[0].id);
  const again = get('/api/sets/draft', `albums=${id}`);
  assert.deepEqual([again.merged, again.order_from, again.tracks[0].id], [true, 'hand', order[0].id]);
  post(`/api/sets/${again.set}`, { title: 'Tides', artist: again.artist, year: again.year, discs: again.discs });
  assert.equal(get(`/api/albums/${id}`).merged, true, 'a client that says nothing of it leaves it');
  post(`/api/sets/${again.set}`, { ...again, merged: false });
  assert.deepEqual([get(`/api/albums/${id}`).merged, get(`/api/albums/${id}`).discs], [false, 2]);
});

test('sets: refused input, and a folder that is not a set', () => {
  const { get, post } = setup();
  const draft = get('/api/sets/draft', 'albums=1');
  assert.equal(post('/api/sets', { ...draft, title: ' ' }).status, 400);
  assert.equal(post('/api/sets', { ...draft, discs: draft.discs.slice(0, 1) }).status, 400);
  assert.equal(post('/api/sets', { ...draft, discs: [{ id: 1 }, { id: 999 }] }).status, 409);
  assert.equal(post(`/api/sets/${'0'.repeat(32)}/ungroup`).status, 404);
  const { place } = get('/api/sets/suggestions')[0];
  post('/api/sets/refuse', { place });
  assert.equal(get('/api/albums/1').set_hint, null);
  post('/api/sets/allow', { place });
  assert.equal(get('/api/albums/1').set_hint.disc, 1);
});

test('album details: corrected, shown everywhere, undone', () => {
  const { get, post } = setup();
  const before = get('/api/albums/2');
  const d = get('/api/albums/2/details');
  assert.deepEqual(d.fields.title, { value: before.title, files: before.title, online: null, edited: false });
  const r = post('/api/albums/2/details', { title: ' The  Ferry ', artist: 'M. Lindqvist', year: '2020', genre: 'folk,, Folk; dub' });
  assert.deepEqual([r.status, r.body.title, r.body.artist, r.body.year, r.body.genre], [200, 'The Ferry', 'M. Lindqvist', 2020, 'folk, dub']);
  assert.ok(r.body.tracks.every(t => t.artist === 'M. Lindqvist'));
  assert.equal(get('/api/albums').find(a => a.id === 2).title, 'The Ferry');
  assert.equal(get('/api/search', 'q=ferry lindqvist').tracks[0].album, 'The Ferry');
  assert.equal(get('/api/albums/2/details').fields.title.edited, true);
  const undone = post('/api/albums/2/details', { title: null, artist: null, year: null, genre: null }).body;
  assert.deepEqual([undone.title, undone.artist, undone.year, undone.genre], [before.title, before.artist, before.year, before.genre]);
});

test('album details: refused input, a compilation, the genres of a set', () => {
  const { get, post } = setup();
  assert.equal(post('/api/albums/2/details', { title: ' ' }).status, 400);
  assert.equal(post('/api/albums/2/details', { year: '20' }).status, 400);
  assert.equal(post('/api/albums/999/details', { title: 'x' }).status, 404);
  const guests = get('/api/albums/8').tracks.map(t => t.artist);
  assert.deepEqual(post('/api/albums/8/details', { artist: 'Nell Arbor' }).body.tracks.map(t => t.artist), guests);
  const draft = get('/api/sets/draft', 'albums=9');
  const id = post('/api/sets', { ...draft, genre: 'Ambient, Drone' }).body.album;
  assert.equal(get(`/api/albums/${id}`).genre, 'Ambient, Drone');
  assert.equal(post(`/api/albums/${id}/details`, { title: 'No' }).status, 400);
  assert.equal(get(`/api/albums/${id}/details`).fields.genre.files, 'Ambient');
});

test('sleep: the music pauses where it is, the device says so, and Play wakes it', () => {
  const { clock, get, post } = setup();
  post('/api/player/play', { album_id: 2, index: 0 });
  clock.advance(30);
  const udn = get('/api/player').zone;
  assert.equal(post('/api/renderers/power', { udn, on: false }).body.renderers.find(r => r.udn === udn).power, 'standby');
  const s = get('/api/player');
  assert.deepEqual([s.standby, s.connected, s.playing, s.position], [true, false, false, 30]);
  clock.advance(100);
  const woken = post('/api/player/resume').body;
  assert.deepEqual([woken.standby, woken.playing, woken.position], [false, true, 30]);
});

test('the sleep timer: in some minutes, after the track, after the album', () => {
  const { clock, get, post } = setup();
  post('/api/player/play', { album_id: 2, index: 0 });
  assert.deepEqual(post('/api/player/sleep', { minutes: 1 }).body.sleep, { after: '', left: 60 });
  clock.advance(61);
  assert.deepEqual([get('/api/player').standby, get('/api/player').sleep], [true, null]);

  post('/api/player/play', { album_id: 2, index: 0 });
  post('/api/player/sleep', { after: 'track' });
  clock.advance(get('/api/player').track.duration + 1);
  let s = get('/api/player');
  assert.deepEqual([s.standby, s.playing, s.index], [true, false, 1], 'Play goes on with the next track');

  post('/api/player/play', { album_id: 2, index: 5 });
  post('/api/player/queue/add', { album_id: 1, where: 'end' });
  post('/api/player/sleep', { after: 'album' });
  clock.advance(get('/api/player').track.duration + 1);
  s = get('/api/player');
  assert.deepEqual([s.standby, s.index], [true, 6]);
  assert.equal(post('/api/player/resume').body.track.album_id, 1);
  assert.equal(post('/api/player/sleep', { after: 'year' }).status, 400);
});

test('playlists: each person has their own, a deleted one comes back for 30 days', () => {
  const { api, clock, get, post } = setup();
  assert.deepEqual([get('/api/playlists').playlists.length, get('/api/playlists').deleted], [3, 1]);
  const p = post('/api/playlists', { name: 'Mine', album_id: 2 }).body;
  assert.equal(p.tracks, 6);
  assert.equal(get('/api/playlists', 'track=201').playlists.find(x => x.id === p.id).has, true);
  const sam = post('/api/profiles', { name: 'Sam' }).body.made;
  const asSam = (method, path, body) => api.handle(method, path, new URLSearchParams({ profile: sam }), body);
  assert.deepEqual(asSam('GET', '/api/playlists').body, { playlists: [], deleted: 0 });
  for (const what of ['rename', 'delete', 'purge']) assert.equal(asSam('POST', `/api/playlists/${p.id}/${what}`, { name: 'x' }).status, 404);
  assert.equal(asSam('POST', '/api/player/play', { playlist: p.id }).status, 404);
  post(`/api/playlists/${p.id}/delete`);
  const gone = () => get('/api/playlists', 'deleted=1').playlists.find(x => x.id === p.id);
  assert.equal(gone().days_left, 30);
  clock.advance(29.5 * 86400);
  assert.equal(gone().days_left, 1);
  clock.advance(86400);
  assert.equal(gone(), undefined);
  assert.equal(post(`/api/playlists/${p.id}/restore`).status, 404);
});

test('shuffled: a track from the history, or played next, has its place when the order comes back', () => {
  for (const how of ['history', 'previous', 'next']) {
    const { get, post } = setup();
    post('/api/player/shuffle', { on: true });
    post('/api/player/play', { album_id: 2, index: 2 });
    const before = get('/api/player/queue').items.map(q => q.entry);
    const playing = before[0];
    assert.equal(get('/api/player').index, 0, 'the track asked for first, the others dealt after it');
    if (how === 'history') post(`/api/history/${get('/api/history').items.find(h => h.outcome !== 'playing').id}/play`);
    else if (how === 'previous') post('/api/player/previous');
    else post('/api/player/queue/add', { track_ids: [101], where: 'next' });
    post('/api/player/shuffle', { on: false });
    const now = get('/api/player/queue').items.map(q => q.entry);
    const came = now.findIndex(e => !before.includes(e));
    assert.equal(now.length, before.length + 1, how);
    assert.equal(came - now.indexOf(playing), how === 'previous' ? -1 : 1, how);
  }
});

test('shuffled: what was added at the end has its place in the order kept too', () => {
  const { get, post } = setup();
  const tracks = () => get('/api/player/queue').items.map(q => q.id);
  post('/api/player/shuffle', { on: true });
  post('/api/player/play', { album_id: 2 });
  const album = [201, 202, 203, 204, 205, 206];
  post('/api/player/queue/add', { track_ids: [101], where: 'end' });
  post('/api/player/queue/jump', { pos: album.length });
  post('/api/player/queue/add', { track_ids: [102], where: 'next' });
  const s = post('/api/player/shuffle', { on: false }).body;
  assert.deepEqual(tracks(), [...album, 101, 102]);
  assert.deepEqual([s.index, s.has_next], [album.length, true], 'the music goes on after it');
});

test('a playlist plays: from a line, shuffled, or after what is there', () => {
  const { get, post } = setup();
  const p = get('/api/playlists').playlists[0].id, tracks = get(`/api/playlists/${p}`).items.map(i => i.id);
  assert.ok(tracks.includes(null), 'the file of one is gone');
  const queue = () => get('/api/player/queue').items.map(i => i.id), here = tracks.filter(Boolean);
  assert.equal(post('/api/player/play', { playlist: p, item: 7 }).body.track.id, 501);
  assert.deepEqual(queue(), here);
  assert.equal(post('/api/player/queue/add', { playlist: p }).body.queue_length, 14);
  const s = post('/api/player/play', { playlist: p, shuffle: true }).body;
  assert.deepEqual([s.shuffle, s.index, queue().sort()], [true, 0, [...here].sort()]);
  post('/api/player/shuffle', { on: false });
  assert.deepEqual(queue(), here);
  const empty = get('/api/playlists').playlists.find(x => !x.tracks).id;
  const no = post('/api/player/play', { playlist: empty });
  assert.deepEqual([no.status, no.body.error], [409, 'this playlist is empty']);
  assert.equal(post('/api/player/play', { playlist: 'no-such-playlist-1' }).status, 404);
});

test('episodes in playlists and in the queue: for who follows them, and they go on where they stopped', () => {
  const { api, get, post } = setup();
  const sam = post('/api/profiles', { name: 'Sam' }).body.made;
  const asSam = (method, path, body) => api.handle(method, path, new URLSearchParams({ profile: sam }), body);
  const start = post('/api/playlists', { name: 'Off', track_ids: [101, 100000001001] }).body;
  assert.deepEqual([start.tracks, start.episodes, start.missing], [1, 0, 1], 'podcasts are off');
  post('/api/settings/podcasts', { on: true });
  const on = get('/api/podcasts').go_on, p = post('/api/playlists', { name: 'Both', track_ids: [101, on.id, 203, 5] }).body;
  assert.deepEqual([p.tracks, p.episodes, p.missing], [3, 1, 1]);
  assert.equal(get('/api/playlists', `track=${on.id}`).playlists.find(x => x.id === p.id).has, true);
  const line = get(`/api/playlists/${p.id}`).items[1];
  assert.deepEqual([line.kind, line.can_play, line.why, line.position, line.artist, line.id], ['episode', true, '', on.position, line.album, on.id]);
  const s = post('/api/player/play', { playlist: p.id, item: line.item }).body;
  assert.deepEqual([s.track.id, s.queue_length, s.position], [on.id, 3, Math.floor(on.position - 5)]);
  const q = get('/api/player/queue').items;
  assert.deepEqual([q[1].position > 0, q[1].played, 'position' in q[0]], [true, false, false]);
  post('/api/player/repeat', { mode: 'all' });
  post('/api/player/next');
  assert.equal(post('/api/player/next').body.track.id, 101, 'there is music in it: it begins again');
  assert.equal(asSam('POST', '/api/player/queue/add', { track_ids: [on.id] }).status, 404);
  assert.equal(asSam('POST', '/api/player/queue/add', { track_ids: [101, on.id] }).body.missing, 1);
  post(`/api/podcasts/${on.podcast}/remove`);
  const left = get(`/api/playlists/${p.id}`);
  assert.deepEqual([left.items[1].can_play, left.items[1].why, left.episodes, left.duration], [false, 'left', 1, left.items[0].duration + left.items[2].duration]);
  assert.equal(post('/api/player/play', { playlist: p.id }).body.queue_length, 2);
});

test('the demo has playlists: of tracks that are there, and a deleted one', () => {
  const { createDemoData } = require('../demo/demo-data.js');
  const data = createDemoData(require('../demo/demo-albums.js'), D);
  const api = createFakeApi(data);
  const get = (p, q = '') => api.handle('GET', p, new URLSearchParams(q)).body;
  const { playlists, deleted } = get('/api/playlists');
  assert.deepEqual([playlists.length, playlists[0].name, playlists[0].tracks], [4, 'Demo mix', 15]);
  assert.equal(deleted, 1);
  for (const p of playlists) {
    assert.equal(p.covers.length, 4);
    assert.ok(get(`/api/playlists/${p.id}`).items.every(i => i.id !== null && i.title));
  }
});

test('podcasts: each person follows their own, and an episode goes on where they stopped', () => {
  const { api, clock, get, post } = setup();
  post('/api/settings/podcasts', { on: true });
  const list = get('/api/podcasts');
  assert.deepEqual(list.podcasts.map(p => p.title), ['Night Drive', 'Small Rooms', 'The Harbour Hour', 'Two Turntables, One Kitchen']);
  assert.equal(list.podcasts[0].new, 1);
  const on = list.go_on;
  assert.ok(on.position > 0 && !on.played);
  const s = post('/api/player/play', { episode: on.id }).body;
  assert.deepEqual([s.track.kind, s.track.album_id, s.queue_length, s.position], ['episode', 0, 1, Math.floor(on.position - 5)]);
  clock.advance(100);
  assert.equal(get(`/api/podcasts/episodes/${on.id}`).position, on.position + 95);
  assert.equal(post('/api/player/jump', { seconds: 30 }).body.position, Math.floor(on.position + 125));
  assert.equal(get('/api/player/queue').items[0].podcast, on.podcast);
  post('/api/player/pause');
  post('/api/player/play', { track_ids: [101] });
  assert.ok(get('/api/history').items.every(h => h.title !== on.title), 'an episode is not in the history');
  assert.equal(post('/api/player/play', { episode: on.id }).body.position, Math.floor(on.position + 120));
  clock.advance(on.duration);
  assert.equal(get('/api/player').playing, false);
  assert.equal(get(`/api/podcasts/episodes/${on.id}`).played, true);
  const sam = post('/api/profiles', { name: 'Sam' }).body.made;
  const asSam = (method, path, body) => api.handle(method, path, new URLSearchParams({ profile: sam }), body);
  assert.deepEqual(asSam('GET', '/api/podcasts').body, { podcasts: [], go_on: null });
  assert.equal(asSam('GET', `/api/podcasts/episodes/${on.id}`).status, 404);
  assert.notEqual(asSam('POST', '/api/player/play', { episode: on.id }).status, 200);
});

test('an episode is liked: by who follows it, the last liked first, also when it is told later', () => {
  const { api, clock, get, post } = setup();
  assert.equal(post('/api/like', { kind: 'episode', id: 1, liked: true }).status, 404, 'podcasts are off');
  post('/api/settings/podcasts', { on: true });
  const [a, b] = [get('/api/podcasts/1').items[2], get('/api/podcasts/3').items[0]], likes = () => get('/api/podcasts/liked').items.map(e => e.id);
  for (const e of [a, b]) {
    assert.deepEqual(post('/api/like', { kind: 'episode', id: e.id, liked: true }).body, { kind: 'episode', id: e.id, liked: true });
    clock.advance(1);
  }
  assert.deepEqual([likes(), get('/api/podcasts/liked').total, get('/api/podcasts/liked').items[0].podcast_title], [[b.id, a.id], 2, 'The Harbour Hour']);
  assert.equal(get('/api/podcasts/1').items[2].liked, true);
  assert.equal(post('/api/player/play', { episode: a.id }).body.track.liked, true);
  const line = (id, on, at) => ({ id, what: 'like', kind: 'episode', at, profile: 'main', podcast: b.podcast, episode: b.id, title: b.title, published: b.published, on });
  assert.deepEqual(post('/api/outbox', { server: 'demo', now: 2000, before: null, lines: [line('a-like-told-later-1', false, 2000), line('a-like-told-later-2', true, 1000)] }).body.lines.map(l => l.is), ['taken', 'older']);
  assert.deepEqual(likes(), [a.id]);
  const sam = post('/api/profiles', { name: 'Sam' }).body.made, asSam = (method, path, body) => api.handle(method, path, new URLSearchParams({ profile: sam }), body);
  assert.equal(asSam('POST', '/api/like', { kind: 'episode', id: a.id, liked: true }).status, 404);
  assert.deepEqual(asSam('GET', '/api/podcasts/liked').body, { total: 0, items: [], more: false });
});

test('how far somebody got in an episode, told later: the last word by time, for who follows it', () => {
  const { get, post } = setup();
  post('/api/settings/podcasts', { on: true });
  // the test's clock stands long before the invented places: said now, by a client whose place is the first one
  const on = get('/api/podcasts/1').items[0], at = 1000;
  let n = 0;
  const line = more => ({ id: `a-place-told-later-${n++}`, what: 'episode', at, profile: 'main', podcast: on.podcast, episode: on.id, title: on.title, published: on.published, position: 700, played: false, ...more });
  const said = (...lines) => post('/api/outbox', { server: 'demo', now: at, before: null, lines }).body.lines.map(a => a.why || a.is);
  const first = line();
  assert.deepEqual(said(first, first, line({ at: at - 9, position: 90 }), line({ title: 'Another', published: 1 }), line({ profile: 'gone' }), line({ position: null })),
    ['taken', 'known', 'older', 'episode', 'profile', 'line']);
  assert.equal(get(`/api/podcasts/episodes/${on.id}`).position, 700);
  post('/api/settings/podcasts', { on: false });
  assert.deepEqual(said(line()), ['off']);
});

test('a podcast: its episodes by the page, played by hand, added, and no longer followed', () => {
  const { get, post } = setup();
  post('/api/settings/podcasts', { on: true });
  const p = get('/api/podcasts/1');
  assert.deepEqual([p.items.length, p.more, p.episodes], [50, true, 65]);
  assert.deepEqual([get('/api/podcasts/1', 'start=50').items.length, get('/api/podcasts/1', 'new=1').items.length], [15, 1]);
  assert.equal(post(`/api/podcasts/episodes/${p.items[0].id}`, { played: true }).body.new, false);
  assert.equal(get('/api/podcasts/1').new, 0);
  assert.equal(post('/api/podcasts/look', { link: 'nothing.example' }).status, 404);
  assert.equal(post('/api/podcasts/add', { found: 'old' }).status, 410);
  const found = post('/api/podcasts/look', { link: 'attic.example' }).body;
  assert.equal(get('/api/podcasts').podcasts.length, 4);
  assert.equal(post('/api/podcasts/add', { found: found.found }).body.new, 1);
  assert.equal(get('/api/podcasts').podcasts.length, 5);
  post('/api/podcasts/1/remove');
  assert.equal(get('/api/podcasts').podcasts.length, 4);
  assert.equal(post('/api/podcasts/1/restore').body.title, 'Night Drive');
});

test('an episode, as on the server: the word said by hand stays, it does not begin again, and who follows a podcast has something', () => {
  const { api, clock, get, post } = setup();
  post('/api/settings/podcasts', { on: true });
  const on = get('/api/podcasts').go_on, played = () => get(`/api/podcasts/episodes/${on.id}`).played;
  post('/api/player/play', { episode: on.id });
  clock.advance(60);
  post(`/api/podcasts/episodes/${on.id}`, { played: true });
  clock.advance(60);
  assert.equal(played(), true);
  post('/api/player/play', { episode: on.id, from_start: true });
  clock.advance(60);
  assert.equal(played(), false, 'heard once more');
  clock.advance(on.duration - 60 - 50);
  assert.equal(played(), true, 'at its end');
  post('/api/player/seek', { position: 600 });
  clock.advance(60);
  assert.equal(played(), false, 'back in the middle');
  for (const mode of ['one', 'all']) {
    post('/api/player/play', { track_ids: [101] });
    post('/api/player/repeat', { mode });
    post('/api/player/play', { episode: on.id, from_start: true });
    assert.equal(get('/api/player').has_next, false, mode);
    clock.advance(on.duration + 5);
    assert.equal(get('/api/player').playing, false, mode);
  }
  const sam = post('/api/profiles', { name: 'Sam' }).body.made, empty = () => get('/api/profiles').profiles.find(p => p.id === sam).empty;
  assert.equal(empty(), true);
  const asSam = (path, body) => api.handle('POST', path, new URLSearchParams({ profile: sam }), body);
  asSam('/api/podcasts/add', { found: asSam('/api/podcasts/look', { link: 'attic.example' }).body.found });
  assert.equal(empty(), false);
});

test('podcasts are off until they are turned on, and off again ends the one that plays', () => {
  const { api, clock, get, post } = setup();
  const status = p => api.handle('GET', p, new URLSearchParams()).status;
  assert.equal(get('/api/status').podcasts, false);
  assert.equal(status('/api/podcasts'), 404);
  post('/api/settings/podcasts', { on: true });
  assert.equal(get('/api/status').podcasts, true);
  const e = get('/api/podcasts/1').items[0];
  post('/api/player/play', { episode: e.id, from_start: true });
  clock.advance(100);
  post('/api/settings/podcasts', { on: false });
  const s = get('/api/player');
  assert.deepEqual([s.playing, s.track, s.queue_length], [false, null, 0]);
  assert.equal(status('/api/podcasts/1'), 404);
  post('/api/settings/podcasts', { on: true });
  assert.equal(Math.round(get(`/api/podcasts/episodes/${e.id}`).position), 100);
});

test('a jam: friends come in, add songs in turn, and are gone with it', () => {
  const { api, clock, get, post } = setup();
  assert.equal(get('/api/status').jam, '');
  assert.equal(api.handle('GET', '/api/jam', new URLSearchParams()).status, 404);
  assert.deepEqual(post('/api/settings/jam', { on: true }).body, { on: true, off: '', built: true });
  post('/api/player/play', { album_id: 2, index: 0 });
  assert.equal(get('/api/status').jam, 'can');
  const begun = post('/api/jam/start').body;
  assert.equal(begun.running, true);
  assert.match(begun.address, /^https:\/\/music\.example\.com\/jam#[a-z2-9]{43}$/);
  assert.equal(post('/api/jam/start').status, 409);
  clock.advance(30);
  const s = get('/api/jam');
  assert.deepEqual(s.guests.map(g => [g.name, g.added, g.waiting]), [['Lea', 3, 3], ['Tom', 2, 2]]);
  const waits = () => get('/api/player/queue').items.slice(1).map(it => it.guest || 0);
  assert.deepEqual(waits(), [1, 2, 0, 1, 2, 0, 1, 0, 0, 0]);
  post('/api/player/play', { album_id: 1, index: 0 });
  assert.equal(waits().filter(Boolean).length, 5, 'the guests\' songs stay when other music is played');
  assert.equal(post('/api/jam/name', { name: ' ' }).status, 400);
  assert.equal(post('/api/jam/name', { name: 'Kim' }).body.name, 'Kim');
  const less = post('/api/jam/away', { guest: 1 }).body;
  assert.deepEqual([less.guests.length, less.address, waits().includes(1)], [1, '', false]);
  assert.notEqual(post('/api/jam/code').body.address, begun.address);
  assert.equal(post('/api/jam/end').body.running, false);
  assert.equal(get('/api/status').jam, 'can');
  assert.equal('guest' in get('/api/player/queue').items[0], false);
});

test('a jam follows the rules of the queue on the server', () => {
  const { clock, get, post } = setup();
  post('/api/settings/jam', { on: true });
  post('/api/player/play', { album_id: 2, index: 0 });
  post('/api/player/repeat', { mode: 'all' });
  post('/api/player/incognito', { on: true });
  assert.equal(post('/api/jam/start').body.why, 'private');
  post('/api/player/incognito', { on: false });
  post('/api/jam/start');
  assert.equal(get('/api/player').repeat, 'off');
  assert.equal(post('/api/player/repeat', { mode: 'one' }).status, 409);
  assert.equal(post('/api/player/shuffle', { on: true }).status, 409);
  clock.advance(30);
  const items = () => get('/api/player/queue').items, guests = () => items().slice(get('/api/player').index + 1).map(it => it.guest || 0);
  const now = guests();
  assert.deepEqual(now.slice(0, 5), [1, 2, 0, 1, 2]);

  const house = () => items().filter(it => it.pos > 0 && !it.guest).map(it => it.entry), [a, b] = house();
  const at = entry => items().find(it => it.entry === entry).pos;
  post('/api/player/queue/move', { entry: b, pos: at(b), to: at(b) - 1 });
  assert.deepEqual([house().slice(0, 2), guests()], [[b, a], now], 'among the own songs, and the turns stay');
  const theirs = items().find(it => it.guest);
  assert.equal(post('/api/player/queue/move', { entry: theirs.entry, pos: theirs.pos, to: theirs.pos + 1 }).status, 409);
  post('/api/player/queue/add', { track_ids: [301], where: 'next' });
  assert.deepEqual(guests().slice(0, 5), [1, 2, 0, 1, 2]);
  assert.equal(items().find(it => it.pos > 0 && !it.guest).id, 301, 'the first of the house, in its turn');
  const waiting = guests().filter(Boolean).length, second = house()[1];
  post('/api/player/queue/jump', { entry: second, pos: at(second) });
  assert.equal(guests().filter(Boolean).length, waiting, 'nobody of the guests is passed over');

  post('/api/jam/end');
  assert.equal(get('/api/player').repeat, 'all', 'as it was before');
  post('/api/jam/start');
  assert.deepEqual([...new Set(guests())], [0], 'what waits is the house\'s');
  post('/api/player/queue/add', { track_ids: [302] });
  clock.advance(7);
  assert.deepEqual(get('/api/jam').guests.map(g => [g.name, g.added, g.waiting]), [['Lea', 0, 0]]);
  post('/api/jam/away', { guest: 1 });
  clock.advance(30);
  assert.deepEqual(get('/api/jam').guests, [], 'the code is over with it');
  post('/api/player/pause');
  clock.advance(31 * 60);
  assert.equal(get('/api/jam').running, false, 'half an hour without music');
});

test('a jam: a guest who is gone and whose song waits again stops nothing', () => {
  const { clock, get, post } = setup();
  post('/api/settings/jam', { on: true });
  post('/api/player/play', { album_id: 2, index: 0 });
  post('/api/jam/start');
  clock.advance(30);
  get('/api/jam');
  post('/api/player/next');
  assert.equal(get('/api/player/queue').items[1].guest, 1);
  post('/api/jam/away', { guest: 1 });
  post('/api/player/previous');
  post('/api/player/queue/add', { track_ids: [303] });
  assert.equal(get('/api/player/queue').items.length > 3, true);
});

test('a jam: what a guest added counts for nobody, also after the jam', () => {
  const { clock, get, post } = setup();
  post('/api/settings/jam', { on: true });
  post('/api/player/play', { album_id: 2, index: 0 });
  post('/api/jam/start');
  clock.advance(8);
  clock.advance(8);
  get('/api/jam');
  post('/api/jam/end');
  const next = get('/api/player/queue').items[1], heard = () => get('/api/history', 'limit=50').items.filter(h => h.track_id === next.id).length;
  const before = heard();
  post('/api/player/next');
  clock.advance(60);
  post('/api/player/next');
  assert.equal(heard(), before);
});

test('a jam: a song that a guest adds soon after the end of the music starts it again', () => {
  const { clock, get, post } = setup();
  post('/api/settings/jam', { on: true });
  post('/api/player/play', { track_ids: [201] });
  post('/api/player/seek', { position: 1e6 });  // its last second
  post('/api/jam/start');
  clock.advance(3);
  assert.equal(get('/api/player').playing, false);
  clock.advance(12);  // Lea is there, and adds one
  const p = get('/api/player');
  assert.deepEqual([p.playing, p.index], [true, 1]);
  post('/api/player/pause');
  clock.advance(20);
  assert.equal(get('/api/player').playing, false, 'after Pause only somebody at home');
});
