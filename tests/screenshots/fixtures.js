// Screenshot tests: the API mocked with the fake data of demo/fake-data.js (every album, artist and text is invented).
// The whole API is mocked with page.route(), so no real library is ever involved.

const {
  NOW, ALBUMS, LABELS, tracksFor, albumDetail, RENDERERS, player, queue, STATS, LIBRARY_STATS, LIBRARIES, waveformJson, metersJson, lyrics, coverSvg, coverCandidates, historyItems,
} = require('../../demo/fake-data.js');
const FAKE = require('../../demo/fake-data.js');
const { createFakeApi } = require('../../demo/fake-api.js');

/** The detailed listening stats, computed by the demo's fake API over an invented history (the clock is fixed). */
function listeningStats(query) {
  const api = createFakeApi({ ...FAKE, HISTORY: FAKE.listenHistory() }, null, () => NOW * 1000);
  return api.handle('GET', '/api/stats/listening', new URLSearchParams(query)).body;
}

/** Duplicate albums and removing a copy (pretended): the demo's fake API over the invented albums, one per page. */
function libraryFiles() {
  const api = createFakeApi({ ...FAKE, HISTORY: [] }, null, () => NOW * 1000);
  return route => {
    const req = route.request();
    const r = api.handle(req.method(), new URL(req.url()).pathname, new URLSearchParams(), req.method() === 'POST' ? req.postDataJSON() : {});
    return route.fulfill({ status: r.status, contentType: 'application/json', body: JSON.stringify(r.body) });
  };
}

/** The albums, tags, queue and sets of a page that changes them (opts.live): the demo's fake API with its state. */
function liveApi(of) {
  const api = createFakeApi({ ...FAKE, HISTORY: [] }, null, () => NOW * 1000);
  if (of === 'podcasts') api.handle('POST', '/api/settings/podcasts', new URLSearchParams(), { on: true });  // an experiment, off at first
  const mine = /^\/api\/(albums(\/\d+)?|albums\/\d+\/(tags|details|titles(\/find)?)|sets(\/.*)?|tags|search|like|status|settings\/radio|radio(\/.*)?|playlists(\/.*)?|player(\/queue)?(\/(add|clear))?)$/;
  const theirs = /^\/api\/(profiles(\/.*)?|admin\/\w+|liked\/tracks|history(\/usage)?|stats(\/listening)?|settings\/theme|player\/\w+)$/;  // what is about who listens
  const heard = /^\/api\/(podcasts(\/.*)?|player\/(?!art)\w+)$/;
  return (route, url) => {
    if (!mine.test(url.pathname) && !(of === 'people' && theirs.test(url.pathname)) && !(of === 'podcasts' && heard.test(url.pathname))) return null;
    const req = route.request();
    const who = req.headers()['x-wax-profile'];
    if (who) url.searchParams.set('profile', who);
    const r = api.handle(req.method(), url.pathname, url.searchParams, req.method() === 'POST' ? req.postDataJSON() : {});
    return route.fulfill({ status: r.status, contentType: 'application/json', body: JSON.stringify(r.body) });
  };
}

/** Mock every API wax-player calls. opts.live: albums, sets, tags and queue keep what the page changes ('podcasts': those and what plays too). opts.player / opts.albums / opts.status override the defaults; opts.setup shows the
 *  first-run wizard with that state; opts.slides: the title that plays slides, as in the app. */
/** Who listens (server/profiles.py): one person, unless a test has more (opts.people; opts.live 'people': the fake API's own, which can change). */
function peopleAnswer(people = [{ id: 'main', name: 'Me', color: 'sand' }]) {
  return { profiles: people.map(p => ({ empty: false, ...p })), profile: 'main', colors: ['sand', 'sky', 'leaf', 'rose', 'lilac', 'coral', 'mint', 'straw'], most: 12 };
}

/** Settings > Updates (server/updates.py public()), fake versions: up to date unless a test says otherwise (opts.update). */
function updateState(over = {}) {
  return {
    current: '1.2.3', release: true, docker: true, started: NOW - 2 * 86400, latest: '1.2.3', published: NOW - 9 * 86400,
    url: 'https://github.com/eboudrant/wax-player/releases/tag/v1.2.3', releases: 'https://github.com/eboudrant/wax-player/releases', newer: false,
    check: { on: true, locked: false, offline: false, checked: NOW - 2 * 3600, error: '' },
    self_update: false, image: '', image_built: 0, base: 0, base_name: '', base_latest: false, base_fix: '', needs_base: 0, needs_base_name: '', needs_image: false, large_change: '', skipped: '', previous: '', data_from: '', trial: false, step: null,
    result: null, old_task: false, can_update: false, can_go_back: false, local: true,
    auto: { available: false, on: false, time: '04:00', why: '', next: 0, urgent: false, last: false },
    ...over,
  };
}

const labelsOf = id => (LABELS[id] || []).map(name => ({ id: name.toLowerCase().replace(/ records$/, ''), name }));
function allLabels(albums) {
  const by = {};
  for (const a of albums) for (const l of labelsOf(a.id)) (by[l.id] ||= { ...l, albums: [] }).albums.push(a.id);
  return Object.values(by).map(l => ({ ...l, count: l.albums.length }));
}

/** A jam at home (server/jam.py): opts.jam true, or what differs from none running. Kept: what was asked of it, in `asked`. */
function jamApi(over) {
  const s = {
    running: false, name: 'Sam', letter: 'S', by: 'main', address: '', code_seconds: 0, seconds: 21600, may_skip: false, player: { udn: RENDERERS.renderers[0].udn, name: RENDERERS.renderers[0].name }, guests: [],
    ...(over === true ? {} : over),
  };
  const code = () => Object.assign(s, { address: `https://music.example.com/jam#${'Zx9_'.repeat(10)}abc`, code_seconds: 840 });
  const does = {
    start: () => { s.running = true; code(); }, code, close: () => { s.address = ''; }, end: () => { s.running = false; s.guests = []; },
    name: b => { s.name = b.name; s.letter = b.name[0].toUpperCase(); }, skip: b => { s.may_skip = b.on; },
    away: b => { s.guests = s.guests.filter(g => g.number !== b.guest); s.address = ''; },
  };
  return { state: s, status: () => (s.running ? 'runs' : 'can'), answer: (what, body) => { does[what]?.(body); return s; } };
}

async function mockApi(page, opts = {}) {
  const jam = opts.jam ? jamApi(opts.jam) : null;
  // the title that plays slides once on a touch screen, in every picture with the bar: only for the test about it (opts.slides)
  if (!opts.slides) await page.addInitScript(() => document.addEventListener('DOMContentLoaded', () => { if (typeof Marquee !== 'undefined') Marquee.playing = () => {}; }));
  await page.clock.setFixedTime(new Date(NOW * 1000));
  const albums = opts.albums || ALBUMS;
  let theme = opts.status?.theme || 'black-hifi';  // the app's theme (Settings > Appearance), as the server keeps it
  let meters = opts.status?.meters || 'dark';  // and the look of its meters, when it has two
  let coverColors = opts.status?.cover_colors || 'off';  // and how much of the cover's colour the player takes: only for the tests about it
  const json = (route, body, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });

  await page.route('**/art/**', route => {
    const name = new URL(route.request().url()).pathname.split('/').pop();
    return route.fulfill({ status: 200, contentType: 'image/svg+xml', body: coverSvg(name.split('-')[0]) });
  });
  const files = libraryFiles();
  const live = opts.live ? liveApi(opts.live) : null;
  await page.route('**/api/**', route => {
    const url = new URL(route.request().url());
    const p = url.pathname;
    const answered = live?.(route, url);
    if (answered) return answered;
    const m = p.match(/^\/api\/albums\/(\d+)$/);
    if (p === '/api/albums') return json(route, albums);
    if (/^\/api\/tracks\/\d+\/waveform$/.test(p)) return json(route, waveformJson(221));
    if (/^\/api\/tracks\/\d+\/lyrics$/.test(p)) return opts.lyrics ? json(route, lyrics(221, opts.lyrics)) : route.fulfill({ status: 404, json: { error: 'not found' } });
    if (p === '/api/settings/lyrics' && 'lyrics' in opts) return json(route, (route.request().postDataJSON()?.on ?? !!opts.lyrics) ? { on: true, synced: 1100, plain: 100, tracks: 12000 } : { on: false });
    if (/^\/api\/tracks\/\d+\/meters$/.test(p)) return json(route, metersJson(221, 3));
    if (m) return json(route, { ...albumDetail(Number(m[1])), labels: opts.labels ? labelsOf(Number(m[1])) : [] });
    if (p === '/api/labels/hidden') {
      const asked = route.request().postDataJSON(), hidden = opts.hidden ||= {};
      if (asked) hidden[asked.id] = asked.hidden;
      return json(route, allLabels(albums).filter(l => hidden[l.id]));
    }
    if (p === '/api/labels' && opts.labels === true && opts.hidden) return json(route, allLabels(albums).filter(l => !opts.hidden[l.id]));
    if (p === '/api/labels') return json(route, opts.labels ? opts.labels === true ? allLabels(albums) : opts.labels : []);
    if (p === '/api/hello') return json(route, { app: 'wax-player', api: 1, version: '1.2.3', can: opts.can || [] });
    if (p === '/api/status') return json(route, { albums: albums.length, tracks: albums.length * 6, music_dir: '/music', scan: LIBRARIES.scan, album_info: { running: false }, version: '1.2.3', jam: jam?.status() || '', profiles: peopleAnswer(opts.people).profiles, profile: 'main', ...opts.status, theme, meters, cover_colors: coverColors });
    if (p === '/api/profiles') return json(route, peopleAnswer(opts.people));
    if (p === '/api/player' && opts.lyrics && opts.player !== null) { const at = player(opts.player); return json(route, { ...at, track: at.track && { lyrics: opts.lyrics, ...at.track } }); }
    if (p === '/api/player') return json(route, opts.player === null ? { ...player(), zone: '', track: null, renderer: null, queue_length: 0 } : player(opts.player));
    if (p === '/api/player/queue') return json(route, opts.queue ? opts.queue(queue()) : queue());
    if (jam && (p === '/api/jam' || p.startsWith('/api/jam/'))) return json(route, jam.answer(p.split('/')[3], route.request().postDataJSON()));
    if (p === '/api/settings/jam') return json(route, { on: !!(route.request().postDataJSON()?.on ?? jam), off: opts.jamOff || '', built: !!(jam || opts.jamOff) });
    if (p === '/api/player/art') return route.fulfill({ status: 200, contentType: 'image/svg+xml', body: coverSvg('fake000000000007') });
    if (p === '/api/renderers') return json(route, RENDERERS);
    if (p === '/api/playing') return json(route, { queue_auto: false, known: true, devices: [], ...opts.playing });
    if (p === '/api/order' && opts.order) {  // { tabs, tags, changed }, as the server has it: a test reads what was saved
      const said = route.request().postDataJSON();
      if (said) for (const [what, own] of Object.entries(said)) Object.assign(opts.order, { [what]: own.length ? own : opts.order.usual[what], changed: own.length ? [what] : [] });
      return json(route, opts.order);
    }
    if (p === '/api/tags' && opts.tags) return json(route, opts.tags.map(tag => ({ tag, count: 2 })));
    if (p === '/api/tags') return json(route, [{ tag: 'late night', count: 2 }, { tag: 'own on vinyl', count: 1 }]);
    if (p === '/api/liked/tracks') return json(route, tracksFor(ALBUMS[0]).slice(2, 3).map(t => ({ ...t, album_id: 1, album: ALBUMS[0].title, art_hash: ALBUMS[0].art_hash })));
    if (p === '/api/stats/library') return json(route, LIBRARY_STATS);
    if (p.startsWith('/api/library/') || p === '/api/sets/suggestions') return files(route);
    const cv = p.match(/^\/api\/albums\/(\d+)\/covers$/);
    if (cv) return json(route, { candidates: coverCandidates(url.searchParams.get('source')) });
    if (p === '/api/covers/image') return route.fulfill({ status: 200, contentType: 'image/svg+xml', body: coverSvg(url.searchParams.get('u').slice(-16)) });
    const ch = p.match(/^\/api\/albums\/(\d+)\/cover$/);
    if (/^\/api\/albums\/\d+\/cover\/upload$/.test(p)) return json(route, { ...albumDetail(Number(p.split('/')[3])), art_hash: 'fake000000000011', cover_source: 'upload' });
    if (ch) return json(route, { ...albumDetail(Number(ch[1])), art_hash: 'fake000000000011', cover_source: 'musicbrainz' });
    if (p === '/api/stats') return json(route, STATS);
    if (p === '/api/stats/listening') return json(route, listeningStats(url.search));
    if (p === '/api/libraries') return json(route, LIBRARIES);
    if (p === '/api/settings/theme') {
      const b = route.request().postDataJSON();
      if ('theme' in b) theme = b.theme;
      if ('meters' in b) meters = b.meters;
      if ('cover_colors' in b) coverColors = b.cover_colors;
      return json(route, { theme, meters, cover_colors: coverColors });
    }
    if (p === '/api/settings/podcasts') return json(route, { on: !!route.request().postDataJSON()?.on, off: '' });
    if (p === '/api/settings/small_stream') return json(route, { on: !!route.request().postDataJSON()?.on, off: '' });
    if (p === '/api/settings/scan_check') return json(route, { scan: { ...LIBRARIES.scan, check_min: route.request().postDataJSON().minutes } });
    if (p === '/api/log') return json(route, { days: 7, today: '2026-12-05', lines: [
        { at: '2026-12-04 22:15:08', text: 'Wax Player 1.2.3 is running' },
        { at: '2026-12-05 09:32:36', text: 'renderer found: Living Room' },
        { at: '2026-12-05 09:38:51', text: 'an episode is fetched for its waveform (228 MB)' },
        { at: '2026-12-05 09:41:17', text: 'an episode gets no waveform or meters: the disk is too full' },
    ] });
    if (p === '/api/history') return json(route, { items: historyItems(), next_before: null });
    if (p === '/api/backup' || p === '/api/backup/settings') {  // a setting saved: the state again
      const b = (d, size) => ({ name: `wax-player-backup-2026120${d}-033000.zip`, size, created: NOW - (9 - d) * 86400, where: 'local', safety: false });
      return json(route, {
        settings: { local_on: true, dir: '', keep: 30, time: '03:30', include_library: false, drive_on: true, drive_keep: 30 }, folder: '/data/backups', keep_choices: [5, 10, 30, 90], local: true,
        status: { running: false, last_ok: NOW - 86400, last_size: 2412000, error: '', drive_last_ok: NOW - 86400, drive_last_size: 2412000 },
        backups: [b(8, 2412000), b(7, 2398000), b(6, 2391000)],
        drive: opts.drive || {
          configured: true, client_id: '1-fake.apps.googleusercontent.com', connected: true, account: 'listener@example.com', pending: null, error: '',
          backups: [{ ...b(8, 2412000), where: 'drive', id: 'drive-8' }, { ...b(7, 2398000), where: 'drive', id: 'drive-7' }],
        },
      });
    }
    if (p === '/api/update/notes') return json(route, { releases: opts.notes || [] });
    if (p === '/api/update' || p.startsWith('/api/update/')) return json(route, updateState(opts.update));
    if (p === '/api/outside') return opts.outside ? json(route, opts.outside) : json(route, { error: 'not found' }, 404);  // server/signin.py
    if (p.startsWith('/api/discogs')) return json(route, { configured: true, username: 'example_listener', error: '', online: true, search: { running: false, done: 8, total: 8, found: 6 }, local: true, ...opts.discogs });
    if (p === '/api/history/usage') return json(route, { listens: 18240, bytes: 18240 * 360, first: NOW - 400 * 86400, limit_mb: 0, limits_mb: [0, 10, 25, 50, 100, 250] });
    if (p === '/api/setup') {
      return json(route, opts.setup ? { needed: true, folders: [], metadata_online: true, metadata_online_locked: false, version: 'dev', ...opts.setup } : { needed: false });
    }
    if (p === '/api/fs') return json(route, { path: '/music', parent: '/', folders: ['Fake Music', 'Live Sets', 'Vinyl Rips'] });
    if (p === '/api/tracks') {
      const sort = url.searchParams.get('sort');  // as server/handler.py: no sort asked for, the newest first
      const key = { title: 'title', artist: 'artist', album: 'album', year: 'year', duration: 'duration', added: 'added', plays: 'plays' }[sort] || (sort ? 'artist' : 'added');
      const desc = (url.searchParams.get('desc') ?? (sort ? '0' : '1')) === '1';
      const all = albums.flatMap(a => tracksFor(a).map(t => ({
        ...t, album_id: a.id, album: a.title, art_hash: a.art_hash, year: a.year, genre: a.genre, added: a.added_at, last_played: t.plays ? NOW - 3600 : null,
      })));
      all.sort((x, y) => (typeof x[key] === 'number' ? x[key] - y[key] : String(x[key]).localeCompare(String(y[key]))) * (desc ? -1 : 1));
      const offset = Number(url.searchParams.get('offset') || 0);
      return json(route, { total: all.length, offset, tracks: all.slice(offset, offset + Number(url.searchParams.get('limit') || 200)) });
    }
    if (p === '/api/search') {
      const tracks = tracksFor(ALBUMS[0]).concat(tracksFor(ALBUMS[8])).filter(t => t.title.toLowerCase().includes('paper'))
        .map(t => ({ ...t, album_id: 1, album: ALBUMS[0].title, art_hash: ALBUMS[0].art_hash }));
      return json(route, { query: url.searchParams.get('q'), tracks });
    }
    return json(route, { error: 'not mocked' }, 404);
  });
}

module.exports = { mockApi, ALBUMS, updateState };
