// The files the page and other clients share (shared/README.md): run with `node --test tests/shared.test.js` (CI: JavaScript job).
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const Acts = require('../static/js/acts.js');
const { made, fakeApi, SHARED } = require('../tools/shared_files.js');
const { withDeviceTest } = require('../tools/fake_devicetest.js');
const { withCare } = require('../tools/fake_care.js');
const { withUpdates } = require('../tools/fake_updates.js');
const { createFakeApi } = require('../demo/fake-api.js');

const json = f => JSON.parse(fs.readFileSync(path.join(SHARED, f), 'utf8'));
const API = json('api.json');

/** What is wrong with a value, against a shape of api.json: [] when nothing is. */
function wrong(value, shape, at) {
  if (Array.isArray(shape)) return Array.isArray(value) ? value.flatMap((v, i) => wrong(v, shape[0], `${at}[${i}]`)) : [`${at} is not a list`];
  if (shape.endsWith('?')) return value === null ? [] : wrong(value, shape.slice(0, -1), at);
  if (shape === 'any') return [];
  if (/^[a-z]/.test(shape)) return typeof value === shape ? [] : [`${at} is ${value === null ? 'null' : typeof value}, not ${shape}`];
  if (typeof value !== 'object' || value === null) return [`${at} is not a ${shape}`];
  const some = Object.entries(API.sometimes[shape] || {}).filter(([k]) => k in value);
  return [...Object.entries(API.types[shape]), ...some].flatMap(([k, s]) => (k in value ? wrong(value[k], s, `${at}.${k}`) : [`${at}.${k} is missing`]));
}

test('the made files are up to date (node tools/shared_files.js makes them)', () => {
  const now = made();
  for (const [file, text] of Object.entries(now)) assert.equal(fs.readFileSync(path.join(SHARED, file), 'utf8'), text, `shared/${file}`);
  assert.deepEqual(fs.readdirSync(path.join(SHARED, 'examples')).sort(), Object.keys(now).filter(f => f.startsWith('examples/')).map(f => f.slice(9)).sort());
});

test("the cover's colour: what is written stays readable, on every theme", () => {
  const CoverColors = require('../static/js/cover-colors.js');
  const themes = Object.fromEntries(json('themes.json').themes.map(t => [t.id, t]));
  const least = (texts, back, what) => {
    for (const [name, text] of Object.entries(texts)) {
      const c = CoverColors.contrast(CoverColors.fromHex(text), CoverColors.fromHex(back));
      assert.ok(c >= 4.5, `${what}: ${name} has ${c.toFixed(2)}`);
    }
  };
  const { cases } = json('cases/cover-colors.json');
  assert.equal(new Set(cases.map(c => c.theme)).size, Object.keys(themes).length);
  for (const c of cases) {
    const own = themes[c.theme].parts[c.part] || themes[c.theme].colors, what = `${c.theme} ${c.part} ${c.cover} ${c.level}`;
    least({ title: own['on-surface'], artist: own['on-surface-v'], facts: own.outline }, c.back, what);
    least(c.card, c.surfaces['surface-low'], `${what}, the details`);
  }
});

test("no colour, or none wanted: nothing is added to the theme's", () => {
  const CoverColors = require('../static/js/cover-colors.js');
  const tokens = Object.fromEntries(Object.entries(json('themes.json').themes[0].colors).map(([k, v]) => [k, CoverColors.fromHex(v)]));
  for (const [cover, level] of [['', 'slight'], [undefined, 'more'], ['#3f5f9e', 'off'], ['#3f5f9e', 'unheard of']]) assert.equal(CoverColors.look(tokens, 'bg', cover, level), null);
});

test('the fake API answers in the shapes of api.json', () => {
  const api = fakeApi();
  for (const [route, { answer }] of Object.entries(API.routes)) {
    const [path, query] = route.split('?');
    assert.deepEqual(wrong(api.handle('GET', path, new URLSearchParams(query), {}).body, answer, route), []);
  }
  const demo = createFakeApi(require('../demo/fake-data.js'), null).handle('GET', '/api/update', new URLSearchParams(), {}).body;  // no release, on the demo site
  assert.deepEqual(wrong(demo, 'ServerUpdate', 'the demo'), []);
});

test('the pretend server takes the PINs that the server takes', () => {
  const api = fakeApi(), none = new URLSearchParams(), { taken, easy, none: bad, says } = json('cases/admin-pin.json');
  const set = (pin, current) => api.handle('POST', '/api/admin/pin', none, { pin, current });
  for (const pin of easy) assert.deepEqual([set(pin).status, set(pin).body.error], [400, says], pin);
  for (const pin of bad.filter(Boolean)) assert.equal(set(pin).status, 400, pin);
  taken.forEach(([pin, four], i) => assert.deepEqual([set(pin, taken[i - 1]?.[0]).status, api.handle('GET', '/api/status', none, {}).body.admin.four_digits], [200, four], pin));
});

test('the pretend server changes a playlist by the rules that every client follows', () => {
  const api = fakeApi(), none = new URLSearchParams(), { tracks, steps } = json('cases/playlists.json');
  const number = { a: 101, b: 102, c: 103, d: 201 };
  const made = api.handle('POST', '/api/playlists', none, { name: 'One', track_ids: tracks.map(t => number[t]) }).body;
  assert.deepEqual(wrong(made, 'PlaylistAdded', 'a new playlist'), []);
  let rev = made.rev;
  for (const step of steps) {
    const { tracks: some, ...body } = step.with, what = JSON.stringify(step);
    const r = api.handle('POST', `/api/playlists/${made.id}/${step.do}`, none, some ? { ...body, track_ids: some.map(t => number[t]) } : body);
    assert.equal(r.status, step.status || 200, what);
    if (r.status !== 200) continue;
    if (step.do !== 'purge') {
      assert.equal(r.body.rev, rev + (step.same ? 0 : 1), what);
      rev = r.body.rev;
      assert.deepEqual([r.body.added, r.body.name], [step.added, step.name || r.body.name], what);
    }
    const page = api.handle('GET', `/api/playlists/${made.id}`, none, {});
    assert.deepEqual(page.status === 200 ? page.body.items.map(i => i.item) : null, step.then, what);
  }
});

test('the pretend server takes what a client tells later, each line once', () => {
  const api = fakeApi(), none = new URLSearchParams();
  const { id, key, tracks } = api.handle('GET', '/api/catalog', none, {}).body.albums[0];
  const line = (n, more) => ({ id: `a-line-of-a-client-${n}`, at: 1.8e9 + n, profile: 'main', ...more });
  const send = (lines, more) => api.handle('POST', '/api/outbox', none, { server: 'demo', now: Date.now() / 1000, before: null, lines, ...more });
  const lines = [
    line(1, { what: 'like', kind: 'album', key, on: true }), line(3, { what: 'like', kind: 'track', key: tracks[0].path, on: true }), line(2, { what: 'like', kind: 'track', key: tracks[0].path, on: false }),
    line(4, { what: 'tag', album: key, tag: 'Late night', on: true }), line(5, { what: 'listen', track: tracks[0].path }), line(6, { what: 'like', kind: 'album', key, on: true, profile: 'gone' }),
    line(7, { what: 'star' }),
  ];
  const first = send(lines);
  assert.deepEqual(wrong(first.body, 'OutboxAnswer', 'outbox'), []);
  assert.deepEqual(first.body.lines.map(a => a.why || a.is), ['taken', 'taken', 'older', 'taken', 'taken', 'profile', 'unknown']);
  assert.deepEqual(send(lines).body.lines.map(a => a.why || a.is), ['known', 'known', 'known', 'known', 'known', 'profile', 'unknown']);
  const album = api.handle('GET', `/api/albums/${id}`, none, {}).body;
  assert.equal(album.liked, true);
  assert.ok(album.tags.includes('Late night'));
  assert.equal(send([], { before: 'never-seen-by-this-server' }).body.again, true);
  assert.equal(send([], { server: 'another' }).status, 409);
});

test('the pretend device test and calibration answer in the shapes of the server', () => {
  let time = 1e12;
  const api = withDeviceTest(fakeApi(), () => time);
  const none = new URLSearchParams();
  const post = (path, body, shape) => {
    const r = api.handle('POST', path, none, body);
    assert.equal(r.status, 200, path);
    assert.deepEqual(wrong(r.body, shape, path), []);
    return r.body;
  };
  const news = run => api.handle('GET', '/api/devicetest', new URLSearchParams({ udn: 'uuid:fake-2', token: run.token }), {}).body;
  let run = post('/api/devicetest/start', { udn: 'uuid:fake-2' }, 'TestRun');
  for (let i = 0; i < 20 && run.state === 'running'; i++) {
    time += 4000;
    run = news(run);
    if (run.ask) run = post('/api/devicetest/answer', { udn: 'uuid:fake-2', token: run.token, ask: run.ask.id, value: 'yes' }, 'TestRun');
  }
  assert.equal(run.state, 'done');
  assert.equal(api.handle('GET', '/api/renderers', none, {}).body.renderers[1].tested.verdict, 'limits');
  post('/api/devicetest/report', { udn: 'uuid:fake-2' }, 'TestReport');
  const clicks = post('/api/calibration/start', {}, 'ClickRun');
  for (let i = 0; i < 6; i++) post('/api/calibration/tap', { token: clicks.token, at: 1 }, 'ClickRun');
  assert.equal(post('/api/calibration/finish', { token: clicks.token }, 'ClickRun').ok, true);
});

test('the pretend backups and services answer in the shapes of the server', () => {
  let time = 1e12;
  const api = withCare(fakeApi(), () => time);
  const none = new URLSearchParams();
  const ask = (path, shape) => {
    const { body } = api.handle('GET', path, none, {});
    assert.deepEqual(wrong(body, shape, path), []);
    return body;
  };
  const post = (path, body) => api.handle('POST', path, none, body);
  assert.equal(post('/api/backup/drive/connect', {}).status, 409);
  post('/api/backup/drive/client', { client_id: 'a', client_secret: 'b' });
  assert.ok(post('/api/backup/drive/connect', {}).body.drive.pending.user_code);
  time += 7000;
  assert.equal(ask('/api/backup', 'Backups').drive.connected, true);
  const { backups: before } = post('/api/backup/settings', { drive_on: true }).body;
  assert.equal(ask('/api/backup', 'Backups').drive.backups.length, 1);
  assert.equal(post('/api/backup/restore', { ...before[0], confirm: 'yes' }).status, 400);
  assert.equal(post('/api/backup/restore', { ...before[0], confirm: 'RESTORE' }).body.restarting, true);
  assert.equal(api.handle('GET', '/api/status', none, {}).status, 503, 'it starts again');
  time += 6000;
  assert.equal(ask('/api/backup', 'Backups').backups[0].safety, true);
  assert.equal(post('/api/discogs/token', { token: 'wrong' }).status, 401);
  post('/api/discogs/token', { token: 'x' });
  assert.equal(ask('/api/discogs', 'Discogs').username, 'listener');
});

test('the pretend server updates itself, restarts, and goes back', () => {
  let time = 1e12;
  const api = withUpdates(createFakeApi(require('../demo/fake-data.js'), null), () => time);
  const none = new URLSearchParams();
  const get = () => api.handle('GET', '/api/update', none, {});
  const good = () => { assert.deepEqual(wrong(get().body, 'ServerUpdate', 'update'), []); return get().body; };
  assert.equal(good().can_update, false);
  api.handle('POST', '/api/update/check', none, {});
  assert.equal(good().can_update, true);
  const update = v => api.handle('POST', '/api/update', none, { version: v, confirm: v });
  assert.equal(update('26.11.0').status, 409);
  assert.equal(update('26.10.0').body.step.state, 'asked');
  time += 3000;
  assert.equal(good().step.state, 'downloading');
  time += 3000;
  assert.equal(get().status, 503, 'it starts again');
  time += 4000;
  assert.equal(good().current, '26.10.0');
  assert.equal(good().result.outcome, 'updated');
  assert.equal(api.handle('GET', '/api/hello', none, {}).body.version, '26.10.0');
  api.handle('POST', '/api/update/back', none, { version: '26.9.0', confirm: '26.9.0' });
  time += 20000;
  assert.deepEqual([good().current, good().skipped, good().result.outcome], ['26.9.0', 'left', 'went_back']);
});

test('the check of a shape finds what is wrong', () => {
  assert.deepEqual(wrong([{ tag: 'a', count: 1, more: true }], ['Tag'], 'x'), []);
  assert.deepEqual(wrong([{ tag: null }], ['Tag'], 'x'), ['x[0].tag is null, not string', 'x[0].count is missing']);
});

test('every theme has its colours, and the parts that have their own', () => {
  const { default: first, themes } = json('themes.json');
  assert.ok(themes.some(t => t.id === first));
  assert.deepEqual(themes.map(t => t.id).sort(), fs.readdirSync(path.join(SHARED, '../static/wax-design/themes')).map(f => f.replace('.css', '')).sort());
  const theme = id => themes.find(t => t.id === id);
  assert.equal(theme('black-hifi').colors.bg, '#161514');
  assert.equal(theme('black-hifi').parts.now.primary, '#ffcc5c');
  assert.equal(theme('blue-glow').colors['browser-bar'], theme('blue-glow').colors.bg, 'a role that follows another follows the theme');
  assert.equal(theme('pixel').radii.lg, 0);
  assert.equal(theme('silver-hifi').light, true);
});

test('Wax is black, and all its letters are easy to read', () => {
  const { default: first, themes } = json('themes.json'), wax = themes.find(t => t.id === 'wax');
  assert.equal(first, 'black-hifi', 'what a client shows for a name it does not know');
  assert.deepEqual([wax.light, wax.colors.bg, wax.colors['on-surface']], [false, '#111111', '#ffffff']);
  for (const part of ['bar', 'now']) assert.deepEqual(wax.parts[part], wax.colors, part);
  const CoverColors = require('../static/js/cover-colors.js');
  for (const back of ['bg', 'surface-low', 'surface', 'surface-high']) for (const ink of ['on-surface', 'on-surface-v', 'outline', 'primary', 'primary-dim', 'success', 'warning', 'danger']) {
    const c = CoverColors.contrast(CoverColors.fromHex(wax.colors[ink]), CoverColors.fromHex(wax.colors[back]));
    assert.ok(c >= 4.5, `${ink} on ${back}: ${c.toFixed(2)}`);
  }
});

test('the figures of Stats: the cases, on the page\'s own code', () => {
  const c = json('cases/stats.json');
  const page = vm.createContext({ Acts, Intl, localStorage: { getItem: () => null, setItem() {} } });
  for (const f of ['js/texts.js', 'texts/en.js']) vm.runInContext(fs.readFileSync(path.join(SHARED, '../static', f), 'utf8'), page);
  vm.runInContext(fs.readFileSync(path.join(SHARED, '../static/js/stats.js'), 'utf8'), page);
  const same = (a, b, what) => assert.equal(JSON.stringify(a), JSON.stringify(b), what);  // made in the page's own world: other Arrays
  for (const [n, text] of c.times) assert.equal(page._hours(n), text);
  for (const [n, text] of c.play_times) assert.equal(page._playTime(n), text);
  for (const [n, text] of c.sizes) assert.equal(page.fmtSize(n), text);
  for (const { max, top, ticks } of c.axes) {
    const a = page._ticks(max);
    same([a.top, a.ticks.map(vm.runInContext('_axisLabel', page))], [top, ticks], `up to ${max}`);
  }
  for (const [days, grain] of c.grains) assert.equal(page._autoGrain(days), grain, `${days} days`);
  for (const { days, grain, today, per_day, is } of c.series) {
    const [y, m, d] = today.split('-').map(Number);
    same(page._series({ days, per_day }, grain, new Date(y, m - 1, d, 15)).map(b => [vm.runInContext('_iso', page)(b.date), b.seconds, b.listens]), is, `by ${grain}`);
  }
  for (const [v, step] of c.steps.is) assert.equal(vm.runInContext('_heatStep', page)(v, c.steps.max), step);
  const week = Array.from({ length: 7 }, () => Array(24).fill(0));
  for (const [d, h, v] of c.peak.heard) week[d][h] = v;
  same(page._heatPeak(week), { hour: c.peak.hour, best: c.peak.best });
});

test('a step of a pretend server takes as long as it says, also when the clock is set meanwhile', t => {
  const none = new URLSearchParams(), post = (api, path, body) => api.handle('POST', path, none, body).body;
  const updates = withUpdates(createFakeApi(require('../demo/fake-data.js'), null)), care = withCare(fakeApi()), devices = withDeviceTest(fakeApi());
  post(updates, '/api/update/check', {});
  const update = post(updates, '/api/update', { version: '26.10.0', confirm: '26.10.0' });
  post(care, '/api/backup/drive/client', { client_id: 'x', client_secret: 'x' });
  post(care, '/api/backup/drive/connect', {});
  const { udn } = devices.handle('GET', '/api/renderers', none, {}).body.renderers[0], tested = post(devices, '/api/devicetest/start', { udn });
  assert.match(tested.token + post(devices, '/api/calibration/start', { udn }).token, /^t\d+c\d+$/);
  const ahead = Date.now() + 30000;
  t.mock.method(Date, 'now', () => ahead);
  assert.deepEqual([update.step.state, updates.handle('GET', '/api/update', none, {}).body.step.state], ['asked', 'asked']);
  assert.ok(care.handle('GET', '/api/backup', none, {}).body.drive.pending);
  assert.equal(devices.handle('GET', '/api/devicetest', new URLSearchParams({ token: tested.token }), {}).body.step, tested.step);
});

test('the album wall: the cases, on the page\'s own code', () => {
  const { albums, cases } = json('cases/wall.json');
  const input = { value: '' };
  const page = vm.createContext({ Acts,
    localStorage: { getItem: () => null, setItem() {} },
    document: { getElementById: id => (id === 'filter-input' ? input : null) },
    browseIsList: () => false,
  });
  vm.runInContext(fs.readFileSync(path.join(SHARED, '../static/js/library.js'), 'utf8'), page);
  for (const c of cases) {
    input.value = c.search || '';
    page.given = { albums, liked: !!c.liked, tag: c.tag || '', sort: c.sort, seed: c.seed || 0 };
    const ids = vm.runInContext(`albums = given.albums; likedOnly = given.liked; tagFilter = given.tag; sortMode = given.sort; _shuffleSeed = given.seed;
      sortedFiltered().map(a => a.id).join()`, page);
    assert.equal(ids, c.ids.join(), c.name);
    if (c.above !== undefined) assert.equal(vm.runInContext('browseMode = "albums"; _albumsFirst(sortedFiltered())', page), c.above, c.name);
  }
});

test('artists, genres, tags and folders: the cases, on the page\'s own code', () => {
  const { albums, cases, folders, qualities } = json('cases/browse.json');
  const page = vm.createContext({ Acts, localStorage: { getItem: () => null, setItem() {} }, document: { getElementById: () => null } });
  for (const f of ['library.js', 'browse.js']) vm.runInContext(fs.readFileSync(path.join(SHARED, '../static/js', f), 'utf8'), page);
  page.given = albums;
  vm.runInContext('albums = given', page);
  const seen = groups => JSON.stringify(groups.map(g => [g.path ?? g.key, g.albums.length]));
  for (const c of cases) assert.equal(seen(page._groupList(c.place, c.search || '', c.sort)), JSON.stringify(c.groups), `${c.place} by ${c.sort} ${c.search || ''}`);
  for (const c of folders) {
    const level = page._folderLevel(c.path);
    assert.equal(seen(level.folders), JSON.stringify(c.folders), `in "${c.path}"`);
    assert.equal(level.here.map(a => a.id).join(), c.here.join(), `in "${c.path}"`);
  }
  for (const c of qualities) assert.equal(page._quality(c), c.is);
});

test('the record labels: the cases, on the page\'s own code', async () => {
  const { albums, labels, cases } = json('cases/labels.json');
  const page = vm.createContext({ Acts, localStorage: { getItem: () => null, setItem() {} }, document: { getElementById: () => null, querySelectorAll: () => [] }, apiGet: async () => labels, window: {}, Hello: { can: async () => false } });
  for (const f of ['library.js', 'browse.js', 'labels.js']) vm.runInContext(fs.readFileSync(path.join(SHARED, '../static/js', f), 'utf8'), page);
  page.given = albums.map(id => ({ id }));
  await vm.runInContext('albums = given; Labels.load()', page);
  for (const c of cases) {
    const { many, single } = vm.runInContext(`Labels.found(${JSON.stringify(c.search || '')}, '${c.sort}')`, page);
    assert.equal(many.map(g => g.key).join(), c.many.join(), c.name);
    assert.equal(single.map(g => g.key).join(), c.single.join(), c.name);
    if (!c.search) assert.equal(vm.runInContext('Labels.without().map(a => a.id).join()', page), c.without.join(), c.name);
  }
});

test('an album\'s page: the cases, on the page\'s own code', () => {
  const { discs, first, lengths } = json('cases/album.json');
  const page = vm.createContext({ Acts, window: { addEventListener() {} }, document: { addEventListener() {}, querySelectorAll: () => [] }, localStorage: { getItem: () => null }, addEventListener() {} });
  for (const f of ['helpers.js', 'album.js', 'discs.js']) vm.runInContext(fs.readFileSync(path.join(SHARED, '../static/js', f), 'utf8'), page);
  for (const c of discs) assert.equal(page._discTitle(c.disc_title, c.album), c.name, `${c.disc_title} in ${c.album}`);
  const Discs = vm.runInContext('Discs', page);
  assert.equal(Discs.FROM, first.from);
  for (const c of first.cases) {
    const album = { tracks: c.discs.flatMap(([disc_no, ids]) => ids.map(id => ({ id, disc_no }))) };
    assert.equal(Discs.many(album) ? Discs.first(album, c) : null, c.disc, c.name);
  }
  for (const c of lengths) assert.deepEqual([page.fmtDuration(c.seconds), page.fmtLength(c.seconds)], [c.track, c.album], `${c.seconds} s`);
});

test('the discs of a set as one disc: the cases, on the page\'s own code', () => {
  const { orders, numbered } = json('cases/one-disc.json');
  const page = vm.createContext({ Acts });
  const OneDisc = vm.runInContext(`${fs.readFileSync(path.join(SHARED, '../static/js/onedisc.js'), 'utf8')};OneDisc`, page);
  const names = list => Array.from(list, t => t.ref);
  for (const c of orders) {
    const tracks = c.tracks.map(([ref, disc, file, file_number, tag_disc, tag_number, missing]) => ({ ref, disc, file, file_number, tag_disc, tag_number, missing: !!missing }));
    const out = OneDisc.orders(tracks, c.albums);
    assert.deepEqual(Object.keys(out).map(k => [k, names(out[k])]), Object.entries(c.out), c.name);
  }
  for (const c of numbered) assert.deepEqual(names(OneDisc.numbered(c.tracks.map(ref => ({ ref })), c.track, c.typed)), c.out, c.name);
});

test('how good the file is that plays: the cases, on the page\'s own code', () => {
  const src = fs.readFileSync(path.join(SHARED, '../static/js/soundquality.js'), 'utf8').split('\nActs.of(')[0];
  const SoundQuality = vm.runInContext(`${src};SoundQuality`, vm.createContext({}));
  for (const { name, track, grade, format } of json('cases/sound-quality.json').cases) {
    const q = SoundQuality.of(track);
    assert.equal(JSON.stringify(q), JSON.stringify(grade && { grade, format }), name);
  }
});

test('an episode\'s title beside the name of its podcast: the cases, on the page\'s own code', () => {
  const src = fs.readFileSync(path.join(SHARED, '../static/js/podcasts.js'), 'utf8').split('const Podcasts = ')[0];
  const titleBeside = vm.runInContext(`${src};titleBeside`, vm.createContext({}));
  for (const { name, podcast, title, short_title, shown } of json('cases/podcasts.json').beside) assert.equal(titleBeside({ title, short_title, artist: podcast }), shown, name);
});

test('podcasts by their newest episode: the cases, on the page\'s own code', () => {
  const src = fs.readFileSync(path.join(SHARED, '../static/js/podcasts.js'), 'utf8').split('const Podcasts = ')[0];
  const byNewest = vm.runInContext(`${src};byNewest`, vm.createContext({}));
  for (const { name, podcasts, shown } of json('cases/podcasts.json').order) {
    const given = podcasts.map(([title, latest]) => ({ title, latest })), before = JSON.stringify(given);
    assert.equal(byNewest(given).map(p => p.title).join(), shown.join(), name);
    assert.equal(JSON.stringify(given), before, 'the list itself is left as it is');
  }
});

test('music for a device that sleeps: the cases, on the page\'s own code', () => {
  const Asleep = vm.runInContext(`${fs.readFileSync(path.join(SHARED, '../static/js/asleep.js'), 'utf8')};Asleep`, vm.createContext({ Acts }));
  const { asks, here, list } = json('cases/asleep.json');
  for (const { name, steps, out } of list) {
    const waits = Asleep.waitingStart();
    const sent = [];
    let tap = null;  // the first one is what the server answers
    for (const [step, start] of steps) {
      if (step === 'open') waits.opened(start);
      if (step === 'close') waits.closed();
      if (step === 'tap') tap = waits.tapped() || tap;
      if (step === 'refused') waits.refused(tap);
      if (step === 'chosen') sent.push(waits.chosen(tap));
    }
    assert.deepEqual(sent.filter(s => s !== null), out, name);
  }
  for (const { name, asks: want, ...start } of asks) assert.equal(Asleep.asksFor(start), want, name);
  for (const { name, out, ...tap } of here) assert.deepEqual(JSON.parse(JSON.stringify(Asleep.fromQueue(tap))), out, name);
});

test('a jump of some seconds, as on the server', () => {
  const api = fakeApi(), none = new URLSearchParams(), send = (p, b) => api.handle('POST', `/api/player/${p}`, none, b);
  const { duration } = send('play', { album_id: 1, index: 0 }).body.track;
  send('pause');
  for (const [at, by, to] of [[60, 30, 90], [60, -30, 30], [12, -30, 0], [duration - 10, 30, duration - 1], [duration - 1, 30, duration - 1]]) {
    send('seek', { position: at });
    assert.equal(send('jump', { seconds: by }).body.position, to);
  }
  for (const seconds of [undefined, '30', true, NaN, 601]) assert.equal(send('jump', { seconds }).status, 400);
});

test('where the track is: the cases, on the page\'s own code', () => {
  for (const c of json('cases/position.json').cases) {
    const clock = { now: 0 };
    const page = vm.createContext({ Acts,
      Date: { now: () => clock.now }, requestAnimationFrame() {}, document: { addEventListener() {}, getElementById: () => null }, Jumps: { waits: () => false }, BrowserPlayer: { udn: 'browser:x', position: () => null },
    });
    vm.runInContext(fs.readFileSync(path.join(SHARED, '../static/js/player.js'), 'utf8'), page);
    page._showPosition = () => {};  // draws; what it remembers is kept below
    for (const s of c.steps) {
      clock.now = s.at;
      if (s.answer) page._anchorTo({ now: { title: s.answer.key }, position: s.answer.position, playing: s.answer.playing }, s.answer.duration);
      if ('seek' in s) page._optimistic({ pos: s.seek });
      if ('tap' in s) page._optimistic({ playing: s.tap });
      assert.equal(vm.runInContext('_shownPos = _expected()', page), s.shown, `${c.name}, at ${s.at} ms`);
    }
  }
});

test('a song that plays in this page starts again: the bar goes back with it', () => {
  const clock = { now: 0, own: 31 };
  const page = vm.createContext({ Acts,
    Date: { now: () => clock.now }, requestAnimationFrame() {}, document: { addEventListener() {}, getElementById: () => null }, Jumps: { waits: () => false }, BrowserPlayer: { udn: 'browser:x', position: () => clock.own },
  });
  vm.runInContext(fs.readFileSync(path.join(SHARED, '../static/js/player.js'), 'utf8'), page);
  page._showPosition = () => {};
  const shown = (now, own, position) => {
    Object.assign(clock, { now, own });
    page._anchorTo({ track: { id: 1 }, index: 0, renderer: { udn: 'browser:x' }, position, playing: true }, 63);
    return vm.runInContext('_shownPos = _expected()', page);
  };
  assert.equal(shown(0, 31, 31), 31);
  assert.equal(shown(1000, 30.5, 30.5), 31, 'a small step back: it stands still');
  assert.equal(shown(2000, 0.4, 0.4), 0.4, 'Play again, from the start');
  assert.equal(shown(3000, 1.4, 1.4), 1.4);
});

test('Now Playing\'s sizes: the cases, on the page\'s own code', () => {
  const NpLayout = require('../static/js/np-layout.js');
  const { measures, cases } = json('cases/now-playing.json');
  for (const c of cases) {
    const { oneLine, twoLines, breakAt, ...m } = { ...measures, ...c.measures };
    const r = NpLayout.solve({ W: c.W, H: c.H, stage: c.stage, measure: () => ({ ...m, infoAt: w => (w >= breakAt ? oneLine : twoLines) }) });
    for (const k of ['wide', 'across', 'gap', 'art', 'panel', 'meters', 'big', 'halves', 'pad', 'one', 'wave', 'under', 'row', 'block']) assert.equal(r[k] || 0, c.is[k] || 0, `${c.name}: ${k}`);
  }
});

test('new albums: the cases, on the page\'s own code', () => {
  const said = [];
  const page = vm.createContext({ Acts, localStorage: { getItem: () => null, setItem() {} }, document: { getElementById: () => null }, artUrl: () => '', actionToast: t => said.push([t.key, t.text]) });
  vm.runInContext(fs.readFileSync(path.join(SHARED, '../static/js/library.js'), 'utf8'), page);
  for (const c of json('cases/new-albums.json').cases) {
    said.length = 0;
    page._announceNewAlbums(c.before, c.after);
    const one = c.after.find(a => a.id === c.fresh[0]);  // more than one at once: one message for all of them
    assert.deepEqual(said, c.fresh.length > 1 ? [['albums', `${c.fresh.length} new albums`]] : c.fresh.map(id => [`album:${id}`, one.title]), c.name);
  }
});

test('the spellings of an artist: the cases, on the page\'s own code', () => {
  const page = vm.createContext({ Acts });
  vm.runInContext(fs.readFileSync(path.join(SHARED, '../static/js/albumedit.js'), 'utf8'), page);
  const loose = vm.runInContext('AlbumEdit.loose', page);
  const c = json('cases/album-edit.json');
  for (const [a, b] of c.same) assert.equal(loose(a), loose(b), `${a}, ${b}`);
  for (const [a, b] of c.other) assert.notEqual(loose(a), loose(b), `${a}, ${b}`);
});
