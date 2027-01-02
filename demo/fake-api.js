// The demo site's API: wax-player's endpoints answered in the browser from demo/fake-data.js, with state (likes,
// tags, devices, a queue and a simulated player). The demo's service worker (demo/sw.js) calls it for every /api/
// request. Nothing is played: the "device" only moves a clock, like a renderer that reports its position.
// Loaded with require() in Node (tests) and importScripts() in the service worker (as self.WaxFakeApi).

(function (root) {
  function createFakeApi(D, saved, clock = () => Date.now()) {
    const ALBUMS = D.ALBUMS.map(a => ({ ...a, tags: [...a.tags] }));
    const albumById = new Map(ALBUMS.map(a => [a.id, a]));
    const TRACKS = ALBUMS.flatMap(a => D.tracksFor(a).map(t => ({ ...t, album_id: a.id })));
    const trackById = new Map(TRACKS.map(t => [t.id, t]));
    const EDITABLE = ['title', 'artist', 'year', 'genre'];
    const FILES = new Map(ALBUMS.map(a => [a.id, Object.fromEntries(EDITABLE.map(f => [f, a[f]]))]));  // what "the files" say
    const FILE_ARTIST = new Map(TRACKS.map(t => [t.id, t.artist]));
    const FILE_TITLE = new Map(TRACKS.map(t => [t.id, t.title]));

    /** Backups (server/backup.py), pretended: a list of zips that were never written; a restore is refused. */
    const backups = {
      settings: { local_on: true, dir: '', keep: 30, time: '03:30', include_library: false, drive_on: false, drive_keep: 30 },
      list: [1, 2, 3].map(d => {
        const t = new Date(clock() - d * 86400000); t.setHours(3, 30, 0, 0);
        const stamp = t.toISOString().slice(0, 19).replace(/[-:]/g, '').replace('T', '-');
        return { name: `wax-player-backup-${stamp}.zip`, size: 2.4e6 - d * 3e4, created: t.getTime() / 1000, where: 'local', safety: false };
      }),
    };
    /** Settings > Updates (server/updates.py public()): the demo runs no release, so no card and no update. */
    function updateState() {
      return {
        current: 'demo', names: {}, release: false, docker: false, started: clock() / 1000 - 3600, latest: '', published: 0,
        url: 'https://github.com/eboudrant/wax-player/releases', releases: 'https://github.com/eboudrant/wax-player/releases', newer: false,
        check: { on: false, locked: true, offline: false, checked: 0, error: '' },
        self_update: false, image: '', image_built: 0, base: 0, base_name: '', base_latest: false, base_fix: '', needs_base: 0, needs_base_name: '', needs_image: false, large_change: '', skipped: '', previous: '', data_from: '', trial: false, step: null,
        result: null, old_task: false, can_update: false, can_go_back: false, local: true,
        auto: { available: false, on: false, time: '04:00', why: '', next: 0, urgent: false, last: false },
      };
    }
    function backupState() {
      const last = backups.list[0];
      return {
        settings: backups.settings, folder: backups.settings.dir || '/data/backups', keep_choices: [5, 10, 30, 90], local: true, backups: backups.list,
        status: last ? { running: false, last_ok: last.created, last_size: last.size, last_name: last.name, error: '' } : { running: false },
        drive: { configured: false, client_id: '', connected: false, account: '', pending: null, error: '', backups: [] },
      };
    }
    function backupPost(path, body) {
      if (path === '/api/backup/settings') {
        Object.assign(backups.settings, body);
        return { status: 200, body: backupState() };
      }
      if (path === '/api/backup/now') {
        const t = new Date(clock());
        const stamp = t.toISOString().slice(0, 19).replace(/[-:]/g, '').replace('T', '-');
        backups.list.unshift({ name: `wax-player-backup-${stamp}.zip`, size: 2.4e6, created: t.getTime() / 1000, where: 'local', safety: false });
        backups.list = backups.list.slice(0, backups.settings.keep);
        return { status: 200, body: backupState() };
      }
      if (path === '/api/backup/restore') return { status: 409, body: { error: 'The demo has no data to restore' } };
      if (path.startsWith('/api/backup/drive/')) return { status: 409, body: { error: 'The demo cannot connect to Google Drive' } };
      return { status: 404, body: { error: 'not found' } };
    }

    /** Removing duplicate copies (server/trash.py), pretended: nothing exists to remove, the trash is a list. */
    const removal = { removed: new Set(), trash: [] };
    function trashStatus() {
      const size = removal.trash.reduce((n, f) => n + f.size, 0);
      return {
        writable: true, local: true, trash_files: removal.trash.length, trash_size: size,
        folders: [{ display: '/volume1/music', writable: true, trash_files: removal.trash.length, trash_size: size }],
      };
    }
    function removalPlan(body) {
      const g = body.album_id !== body.keep_id && duplicates().groups.find(x => x.albums.some(a => a.id === body.album_id) && x.albums.some(a => a.id === body.keep_id));
      if (!g) return null;
      const a = g.albums.find(x => x.id === body.album_id), k = g.albums.find(x => x.id === body.keep_id);
      const files = Array.from({ length: Math.min(a.track_count, 12) }, (_, i) => `${a.folder.replace('/volume1/music/', '')}/${String(i + 1).padStart(2, '0')}.flac`);
      return {
        album: { id: a.id, title: a.title, artist: a.artist, folder: a.folder }, keep: { id: k.id, title: k.title, artist: k.artist, folder: k.folder },
        whole_folder: g.level !== 'error', files, extra_files: g.level !== 'error' ? [`${a.folder.replace('/volume1/music/', '')}/cover.jpg`] : [],
        size: files.length * 31e6,
      };
    }
    function removalPost(path, body) {
      if (path === '/api/library/trash/empty') {
        if (body.confirm !== 'DELETE') return { status: 400, body: { error: 'the confirmation does not match' } };
        const n = removal.trash.length, size = trashStatus().trash_size;
        removal.trash = [];
        return { status: 200, body: { deleted_files: n, deleted_size: size } };
      }
      if (path === '/api/library/remove/batch/plan' || path === '/api/library/remove/batch') {
        const items = Array.isArray(body.items) ? body.items : [];
        const plans = items.map(removalPlan);
        if (!items.length || plans.some(x => !x)) return { status: 409, body: { error: 'these albums are not all duplicates' } };
        const files = plans.reduce((n, x) => n + x.files.length + x.extra_files.length, 0);
        const summary = { items: plans, count: plans.length, files, size: plans.reduce((n, x) => n + x.size, 0), confirm: `REMOVE ${plans.length}` };
        if (path.endsWith('/plan')) return { status: 200, body: summary };
        if (body.confirm !== summary.confirm) return { status: 400, body: { error: 'the confirmation does not match' } };
        for (const x of plans) {
          removal.removed.add(x.album.id);
          for (const f of [...x.files, ...x.extra_files]) removal.trash.push({ path: f, size: 31e6 });
        }
        return { status: 200, body: { done: plans.map(x => ({ id: x.album.id, title: x.album.title, moved: x.files.length + x.extra_files.length })), moved: files, trash: '/volume1/music/.wax-trash/demo' } };
      }
      const plan = removalPlan(body);
      if (!plan) return { status: 409, body: { error: 'these two albums are not duplicates of each other' } };
      const grp = duplicates().groups.find(g => g.albums.some(a => a.id === body.album_id));
      if (grp && grp.level === 'error' && grp.kind !== 'copies') {
        return { status: 409, body: { error: 'these are not two copies but one album whose tags disagree: fix the tags, nothing is moved' } };
      }
      if (path === '/api/library/remove/plan') return { status: 200, body: plan };
      const plain = v => String(v || '').trim().replace(/[\u2018\u2019\u02bc]/g, "'").replace(/[\u201c\u201d]/g, '"').toLowerCase();
      if (plain(body.confirm) !== plain(plan.album.title)) {
        return { status: 400, body: { error: 'the confirmation does not match' } };
      }
      removal.removed.add(plan.album.id);
      for (const f of [...plan.files, ...plan.extra_files]) removal.trash.push({ path: f, size: 31e6 });
      return { status: 200, body: { ...plan, moved: plan.files.length + plan.extra_files.length, trash: '/volume1/music/.wax-trash/demo' } };
    }

    /** Duplicate albums (server/duplicates.py): invented copies of the first albums, one error and two warnings. */
    function duplicates() {
      if (ALBUMS.length < 6) return { errors: 0, warnings: 0, groups: [] };
      const copy = (a, folder, extra) => ({
        id: a.id, title: a.title, artist: a.artist, year: a.year, format: a.format, track_count: a.track_count,
        duration: a.duration, art_hash: a.art_hash, folder, keep: false, ...extra,
      });
      const [a, b, c, d, e, f] = ALBUMS;  // d, e, f: the ids of the second copies (each copy is an album of its own)
      const groups = [
        { level: 'error', title: b.title, artist: b.artist, same_files: false, kind: 'split',
          differences: [
            { field: 'album', label: 'Album', values: [{ album_id: b.id, value: b.title }, { album_id: d.id, value: `${b.title} (${b.year || 2001})` }] },
            { field: 'artist', label: 'Artist', values: [{ album_id: b.id, value: b.artist }, { album_id: d.id, value: '' }] },
          ],
          tracks: {
            [b.id]: { count: 6, numbers: '1-3, 5, 7-8', files: ['01.flac', '02.flac', '03.flac', '05.flac', '07.flac', '08.flac'], subfolders: [] },
            [d.id]: { count: 2, numbers: '4, 6', files: ['04.flac', '06.flac'], subfolders: [] },
          },
          albums: [
          copy(b, `/volume1/music/${b.artist} - ${b.title}`, { keep: true }),
          copy(b, `/volume1/music/${b.artist} - ${b.title}`, { id: d.id, title: `${b.title} (${b.year || 2001})`, track_count: 2, duration: 480 }),
        ] },
        { level: 'warning', title: a.title, artist: a.artist, same_files: false, albums: [
          copy(a, `/volume1/music/${a.artist} - ${a.title}`, { format: 'FLAC 24/96', keep: true }),
          copy(a, `/volume1/music/Old rips/${a.artist}/${a.title}`, { id: e.id, format: 'MP3' }),
        ] },
        { level: 'warning', title: c.title, artist: c.artist, same_files: true, albums: [
          copy(c, `/volume1/music/${c.artist} - ${c.title}`, { keep: true }),
          copy(c, `/volume1/music/Downloads/${c.title}`, { id: f.id }),
        ] },
      ];
      const left = groups
        .map(g => ({ ...g, albums: g.albums.filter(x => !removal.removed.has(x.id)) }))
        .filter(g => g.albums.length > 1);
      return { errors: left.filter(g => g.level === 'error').length, warnings: left.filter(g => g.level === 'warning').length, groups: left };
    }
    const tracksOf = new Map(ALBUMS.map(a => [a.id, []]));
    for (const t of TRACKS) tracksOf.get(t.album_id).push(t);
    const start = (D.START_ALBUMS || [ALBUMS[0].id, ALBUMS[1].id]).map(id => albumById.get(id));
    // listening history before the visit: the dataset's ([track, ended at, outcome, position]), or one finished
    // listen an hour ago for each counted play. Each listen as /api/history returns it.
    const RAW = D.HISTORY || TRACKS.flatMap(t => Array.from({ length: t.plays || 0 }, () => [t.id, D.NOW - 3600]));
    const counts = (t, heard) => (t.duration < 30 ? false : heard >= Math.min(t.duration / 2, 240));
    const listen = (h, id) => {
      if (!Array.isArray(h)) return h;
      const [track, at, outcome = 'finished', pos] = h;
      const t = trackById.get(track);
      const position = outcome === 'finished' ? t.duration : Math.min(pos ?? t.duration / 2, t.duration);
      return { id, track, started_at: at - position, ended_at: at, position, listened: position, outcome, counted: counts(t, position) };
    };
    const BASE = RAW.filter(h => trackById.has(h[0])).map((h, i) => listen(h, i + 1));
    const LIMITS_MB = [0, 10, 25, 50, 100, 250];
    const ROW_BYTES = 360;

    const initial = () => ({
      likedAlbums: ALBUMS.filter(a => a.liked).map(a => a.id),
      likedTracks: TRACKS.filter(t => t.liked).map(t => t.id),
      tags: Object.fromEntries(ALBUMS.map(a => [a.id, a.tags])),
      plays: Object.fromEntries(TRACKS.filter(t => t.plays).map(t => [t.id, t.plays])),
      lastPlayed: {},
      history: [],  // listens during the visit, as /api/history returns them
      listen: null,  // the open listen: { track, started_at, quiet: started while incognito, never recorded }
      incognito: false,
      cursor: null,  // Back past the start of the queue: the history listen played last
      historyLimit: 0,
      nextListen: 1,  // ids of the visit's listens, after the dataset's
      prunedBefore: 0,  // listens up to this id were removed by the size limit
      selected: D.RENDERERS.selected,
      queueMode: 'device',  // a queue per device, 'shared': one for all (like Spotify), or 'auto', server/player.py
      asleep: Object.fromEntries(D.RENDERERS.renderers.filter(r => r.power === 'standby').map(r => [r.udn, true])),
      zones: {},  // the queues of the other devices: { udn: { queue, index, posBase, cursor } }
      maxVolume: Object.fromEntries(D.RENDERERS.renderers.map(r => [r.udn, r.max_volume])),
      levelling: {},  // volume levelling per device (server/levelling.py): { udn: true }
      meters: {},  // meter settings per device (server/renderers.py meter_settings): { udn: { delay_ms, power_w, sensitivity } }
      edits: {},  // albums corrected by hand (server/albumedits.py): { album id: { title, artist, year, genre } }
      titles: {},  // titles kept from online (server/tracktitles.py): { track id: title }
      titlesBefore: {},  // for Undo: { album id: { track id: title or '' } }
      sets: [],  // albums grouped by hand: { id, sid, title, artist, year, cover, discs: [{ id, name }], inherited, ungrouped }
      notSets: [],  // likely sets the listener refused (their folder)
      regrouped: 0,
      pin: '', pinKnown: false,  // the admins' PIN (server/admins.py), and whether it was typed in this browser
      profile: { name: 'Me', color: 'sand' },  // the first profile (server/profiles.py): what is its own is in this state, as before there were others
      others: [],  // the others: { id, name, color, and what is theirs: likedAlbums, likedTracks, plays, lastPlayed, prunedBefore, incognito, theme, meterLook, coverColors }
      theme: D.theme || 'black-hifi',  // the profile's theme (server/appearance.py, Settings > Appearance)
      meterLook: 'dark',  // the look of its meters, when it has two
      volume: 32,
      queue: [...D.tracksFor(start[0]), ...D.tracksFor(start[1]).slice(0, 2)].map((t, i) => ({ entry: i + 1, track: t.id })),
      nextEntry: 9,
      index: 1,
      playing: false,
      stopped: false,
      posBase: 83,
      posAt: 0,
      version: 1,
    });
    let s = Object.assign(initial(), saved || {});
    let dirty = false;
    const changed = () => { dirty = true; };

    // ── profiles (server/profiles.py): who this request is about (?profile=: the demo's worker puts the page's header there) ──
    const MAIN = 'main', PERSON_COLORS = ['sand', 'sky', 'leaf', 'rose', 'lilac', 'coral', 'mint', 'straw'], MOST_PROFILES = 12;
    let who = MAIN;
    const others = () => s.others || (s.others = []);  // a visit saved before there were profiles has none
    const chosen = id => (others().some(o => o.id === id) ? id : MAIN);
    const mine = (id = who) => others().find(o => o.id === id) || s;
    const profilePlace = id => (s.profileOrder || []).indexOf(id) + 1;
    const profiles = () => [{ id: MAIN, ...(s.profile || { name: 'Me', color: 'sand' }), admin: s.profile?.admin !== false }, ...others().map(({ id, name, color, admin }) => ({ id, name, color, admin: !!admin }))].map(p => ({ ...p, place: profilePlace(p.id) }));  // whatever their places, `main` is the first: the page sorts
    const isAdmin = () => profiles().find(p => p.id === who).admin;
    const admin = () => ({ pin: !!s.pin, device: !!s.pin && !!s.pinKnown, may: !s.pin || (!!s.pinKnown && isAdmin()), four_digits: s.pin?.length === 4 });
    const hasData = o => !!(o.likedAlbums.length || o.likedTracks.length || Object.keys(o.plays).length || s.history.some(h => h.by === o.id) || playlistsOf(o).length || o.podcasts?.follows.length || Object.keys(o.podcasts?.places || {}).length);

    // ── playlists (server/playlists.py): each person's own ──
    const PLAYLIST_DAYS = 30, PLAYLIST_LINES_BACK = 3600, PLAYLISTS_MOST = 500, PLAYLIST_LINES = 50000, PLAYLIST_NAME = 200;
    /** Of this profile, those that can still come back too: { id, name, created, changed, rev, next, deleted_at, lines: [{ item, track, removed_at, once, was? }] }.
        `was`: { title, artist, album, duration } of a track whose file is gone. */
    function playlistsOf(o = mine()) {
      if (!o.playlists) o.playlists = o === s ? (D.PLAYLISTS || []).map(p => ({ created: p.changed, rev: 1, deleted_at: null, ...p, next: p.tracks.length + 1, lines: p.tracks.map((x, i) => ({ item: i + 1, removed_at: null, once: '', ...(typeof x === 'number' ? { track: x } : { track: null, was: x }) })) })) : [];
      const t = now();
      o.playlists = o.playlists.filter(p => p.deleted_at === null || p.deleted_at > t - PLAYLIST_DAYS * 86400);
      for (const p of o.playlists) p.lines = p.lines.filter(l => l.removed_at === null || l.removed_at > t - PLAYLIST_LINES_BACK);
      return o.playlists;
    }

    /** What this person may put in a list or a queue: a track, or an episode of a podcast they follow. */
    const canQueue = id => trackById.has(id) || (!!s.podcastsOn && isEpisode(id) && podcastsOf().follows.includes(episodeOf.get(id).podcast));

    function playlistBrief(p) {
      const lines = p.lines.filter(l => l.removed_at === null), covers = [], here = lines.filter(l => !isEpisode(l.track) || canQueue(l.track));
      for (const l of here) {
        const art = trackById.has(l.track) ? albumNow(trackById.get(l.track).album_id).art_hash : episodeOf.get(l.track)?.of.art_hash;
        if (art && !covers.includes(art) && covers.length < 4) covers.push(art);
      }
      return { id: p.id, name: p.name, tracks: lines.length, episodes: lines.filter(l => isEpisode(l.track)).length, duration: here.reduce((n, l) => n + ((playable(l.track) || l.was)?.duration || 0), 0), covers, created: p.created, changed: p.changed, deleted_at: p.deleted_at, rev: p.rev,
        ...(p.deleted_at === null ? {} : { days_left: Math.max(0, Math.ceil((p.deleted_at - now()) / 86400 + PLAYLIST_DAYS)) }) };
    }

    function playlistsAnswer(deleted, track) {
      const all = playlistsOf(), at = deleted ? 'deleted_at' : 'changed';
      return {
        playlists: all.filter(p => (p.deleted_at !== null) === deleted).sort((a, b) => b[at] - a[at])
          .map(p => ({ ...playlistBrief(p), ...(track === null ? {} : { has: p.lines.some(l => l.removed_at === null && l.track === track && canQueue(track)) }) })),
        deleted: all.filter(p => p.deleted_at !== null).length,
      };
    }

    const playlistHere = (id, deleted = false) => playlistsOf().find(p => p.id === id && (deleted === null || (p.deleted_at !== null) === deleted));

    function playlistPage(p) {
      return { ...playlistBrief(p), items: p.lines.filter(l => l.removed_at === null).map(l => {
        const t = trackById.get(l.track), a = t && albumNow(t.album_id);
        if (isEpisode(l.track)) return episodeLine(l.item, episodeOf.get(l.track));
        return t ? { item: l.item, id: t.id, title: t.title, artist: t.artist, album: a.title, album_id: a.id, art_hash: a.art_hash, duration: t.duration, liked: mine().likedTracks.includes(t.id) }
          : { item: l.item, id: null, title: '', artist: '', album: '', duration: 0, ...l.was, album_id: null, art_hash: '', liked: false };
      }) };
    }

    /** As server/podcasts.py as_line: whoever does not follow the podcast sees what the line keeps. */
    function episodeLine(item, e) {
      const here = canQueue(e.id), kept = { title: e.title, artist: e.of.title, album: e.of.title, album_id: null, duration: e.duration, kind: 'episode', podcast: e.podcast };
      if (!here) return { item, id: e.id, ...kept, art_hash: '', liked: false, short_title: e.title, published: 0, position: 0, played: false, bookmarks: 0, can_play: false, why: 'left', codec: '', bitrate: 0, sample_rate: 0, bits: 0 };
      const { new: _new, gone: _gone, ...told } = episodeJson(e);
      return { item, ...kept, ...told, art_hash: e.of.art_hash, can_play: true, why: '' };
    }

    /** What a playlist gives the queue: { ids, start }, or { status, error }. */
    function playlistToPlay(id, item) {
      const p = playlistHere(id);
      if (!p) return { status: 404, error: 'not found' };
      const lines = p.lines.filter(l => l.removed_at === null), here = lines.filter(l => canQueue(l.track));
      if (!here.length) return { status: 409, error: lines.some(l => isEpisode(l.track)) ? 'nothing in this playlist can be played now' : lines.length ? 'the files of this playlist are gone' : 'this playlist is empty' };
      if ((item ?? null) !== null && !Number.isInteger(item)) return { status: 409, error: 'item must be a number' };
      const at = (item ?? null) === null ? 0 : lines.findIndex(l => l.item === item);
      if (at < 0) return { status: 409, error: 'this track is not in the playlist any more' };
      const start = lines.slice(0, at).filter(l => canQueue(l.track)).length;
      if (start === here.length) return { status: 409, error: isEpisode(lines[at].track) ? 'this episode cannot be played, and nothing comes after it' : 'the file of this track is gone, and nothing comes after it' };
      return { ids: here.map(l => l.track), start };
    }

    function playlistsPost(path, body) {
      const bad = (status, error) => ({ status, body: { error } }), t = now();
      const m = path.match(/^\/api\/playlists(?:\/([\w-]{16,64})\/(add|remove|put_back|move|rename|delete|restore|purge))?$/);
      if (!m) return bad(404, 'not found');
      const [, id, what] = m, all = playlistsOf();
      const named = () => String(body.name ?? '').trim().replace(/\s+/g, ' ');
      const wrongName = () => (!named() ? bad(400, 'a playlist needs a name') : named().length > PLAYLIST_NAME ? bad(400, `a name has ${PLAYLIST_NAME} characters at most`) : null);
      const asked = () => (body.album_id !== undefined && body.album_id !== null ? albumTrackIds(body.album_id) : body.track_ids || []);
      const full = n => all.reduce((sum, p) => sum + p.lines.length, 0) + n > PLAYLIST_LINES;
      const isFull = () => bad(409, `your playlists can have ${PLAYLIST_LINES.toLocaleString('en-US')} tracks in all, deleted ones too: delete one for good to make room`);
      const put = (p, ids, once) => ids.map(track => { p.lines.push({ item: p.next, track, removed_at: null, once }); return p.next++; });
      /** These lines, in this order, right after that one (0: at the start; one that is gone, or none: at the end). */
      const order = (p, items, after) => {
        const before = p.lines.map(l => l.item).join(), going = items.map(i => p.lines.find(l => l.item === i)), stay = p.lines.filter(l => !going.includes(l));
        const own = going.some(l => l.item === after), i = stay.findIndex(l => l.item === after);
        const at = after === 0 ? 0 : own ? p.lines.slice(0, p.lines.findIndex(l => l.item === after)).filter(l => !going.includes(l)).length : i < 0 ? stay.length : i + 1;
        p.lines = [...stay.slice(0, at), ...going, ...stay.slice(at)];
        return p.lines.map(l => l.item).join() !== before;
      };
      const answer = (p, did, more = {}) => {
        if (did) { p.rev += 1; p.changed = t; }
        changed();
        return ok({ ...playlistBrief(p), ...more });
      };
      if (!id) {
        const wrong = wrongName(), there = body.id && all.find(p => p.id === body.id);
        if (wrong) return wrong;
        if (there) return there.deleted_at === null ? answer(there, false, { added: [], missing: 0 }) : bad(409, 'choose another id');
        const ids = asked(), here = ids.filter(canQueue);
        if (ids.length && !here.length) return bad(404, 'not in the library any more');
        if (all.length >= PLAYLISTS_MOST) return bad(409, `you can have ${PLAYLISTS_MOST} playlists, deleted ones too: delete one for good to make room`);
        if (full(here.length)) return isFull();
        s.nextPlaylist = (s.nextPlaylist || 0) + 1;
        const p = { id: body.id || `demo-playlist-${String(s.nextPlaylist).padStart(4, '0')}`, name: named(), created: t, changed: t, rev: 1, next: 1, deleted_at: null, lines: [] };
        all.push(p);
        return answer(p, false, { added: put(p, here, ''), missing: ids.length - here.length });
      }
      const p = playlistHere(id, what === 'purge' ? true : what === 'delete' || what === 'restore' ? null : false);
      if (!p) return bad(404, 'not found');
      const items = [...new Set(body.items || [])];
      if (what === 'purge') {
        mine().playlists = all.filter(x => x !== p);
        changed();
        return ok({ id, purged: true });
      }
      if (what === 'rename') {
        const wrong = wrongName(), did = p.name !== named();
        if (wrong) return wrong;
        p.name = named();
        return answer(p, did);
      }
      if (what === 'delete' || what === 'restore') {
        const did = (p.deleted_at === null) === (what === 'delete');
        if (did) p.deleted_at = what === 'delete' ? t : null;
        return answer(p, did);
      }
      if (what === 'remove' || what === 'put_back') {
        const lines = p.lines.filter(l => items.includes(l.item) && (l.removed_at === null) === (what === 'remove'));
        for (const l of lines) l.removed_at = what === 'remove' ? t : null;
        return answer(p, lines.length > 0);
      }
      if (what === 'move') {
        if (!Number.isInteger(body.after)) return bad(400, 'after must be a number');
        const going = items.filter(i => p.lines.some(l => l.item === i && l.removed_at === null));
        return answer(p, going.length > 0 && order(p, going, body.after));
      }
      const before = body.once ? p.lines.filter(l => l.once === body.once).map(l => l.item) : [];
      if (before.length) return answer(p, false, { added: before, missing: 0 });
      const ids = asked(), here = ids.filter(canQueue);
      if (!ids.length) return bad(400, 'say which tracks: track_ids or album_id');
      if (!here.length) return bad(404, 'not in the library any more');
      if (full(here.length)) return isFull();
      const added = put(p, here, body.once || '');
      if (body.after !== undefined && body.after !== null) order(p, added, body.after);
      return answer(p, true, { added, missing: ids.length - here.length });
    }

    function profilesAnswer() {
      return { profiles: profiles().map(p => ({ ...p, empty: p.id !== MAIN && !hasData(mine(p.id)) })), profile: who, colors: PERSON_COLORS, most: MOST_PROFILES, admin: admin() };
    }

    /** The PIN typed, forgotten here, set, changed or removed. */
    function adminPost(path, body) {
      const bad = (status, error) => ({ status, body: { error, wait: 0 } });
      const right = pin => pin === s.pin;
      if (path === '/api/admin/lock') s.pinKnown = false;
      else if (path === '/api/admin/unlock') {
        if (!s.pin) return bad(409, 'there is no PIN');
        if (!right(body.pin)) return bad(403, 'this is not the PIN');
        s.pinKnown = true;
      } else {
        if (body.pin && !/^[0-9]{4,12}$/.test(body.pin)) return bad(400, 'a PIN is 4 to 12 digits');
        if (/^(.)\1{3}$/.test(body.pin) || (body.pin?.length === 4 && ['0123456789', '9876543210'].some(row => row.includes(body.pin)))) return bad(400, 'That one is easy to guess. Choose another.');
        if (!isAdmin()) return bad(403, 'Only an admin can change this.');
        if (s.pin && !right(body.current)) return bad(403, 'this is not the PIN');
        s.pin = body.pin || '';
        s.pinKnown = !!s.pin;
      }
      changed();
      return { status: 200, body: { admin: admin() } };
    }

    // what everybody may do (server/admins.py)
    const ANYONE = /^\/api\/(player\/.+|playlists(\/.+)?|podcasts\/.+|browser\/.+|history\/\d+\/play|like|outbox|order|scan|albums\/\d+\/.+|sets(\/.+)?|renderers\/(search|select|power|volume_again)|settings\/theme|admin\/.+|outside\/(reserve|prove)|jam\/.+)$/;

    function profilesPost(path, body) {
      const bad = (status, error) => ({ status, body: { error } });
      const m = path.match(/^\/api\/profiles(?:\/([a-z0-9]{1,64})(\/remove)?)?$/);
      if (!m) return bad(404, 'not found');
      const list = profiles(), id = m[1];
      if (id === 'order' && !m[2]) {
        if (!Array.isArray(body.ids) || !body.ids.every(i => typeof i === 'string')) return bad(400, 'ids is the list of all the profiles');
        if (JSON.stringify([...body.ids].sort()) !== JSON.stringify(list.map(p => p.id).sort())) return bad(409, 'the profiles are others by now: look again');
        s.profileOrder = body.ids;
        changed();
        return { status: 200, body: profilesAnswer() };
      }
      if (id && !list.some(p => p.id === id)) return bad(404, 'no such profile');
      const onlyAdmin = id => !list.some(p => p.admin && p.id !== id);
      if (m[2]) {
        if (id === MAIN) return bad(409, 'the first profile stays: it can have another name');
        if (onlyAdmin(id)) return bad(409, 'one admin has to stay: make somebody else one first');
        if (hasData(mine(id))) return bad(409, 'this profile has likes, listens or playlists: it stays');
        s.others = others().filter(o => o.id !== id);
        changed();
        return { status: 200, body: profilesAnswer() };
      }
      const next = {};
      if (!id || 'name' in body) {
        next.name = String(body.name ?? '').trim().replace(/\s+/g, ' ');
        if (!next.name) return bad(400, 'a profile needs a name');
        if (next.name.length > 30) return bad(400, 'a name has 30 characters at most');
        if (list.some(p => p.id !== id && p.name.toLowerCase() === next.name.toLowerCase())) return bad(409, `there is already a profile named ${next.name}`);
      }
      if (body.color) {
        if (!PERSON_COLORS.includes(body.color)) return bad(400, `color must be one of ${PERSON_COLORS.join(', ')}`);
        next.color = body.color;
      }
      if ('admin' in body) {
        if (id && !body.admin && onlyAdmin(id)) return bad(409, 'one admin has to stay: make somebody else one first');
        next.admin = !!body.admin;
      }
      changed();
      if (id) {
        Object.assign(id === MAIN ? (s.profile = { ...list.find(p => p.id === MAIN) }) : mine(id), next);
        return { status: 200, body: profilesAnswer() };
      }
      if (list.length >= MOST_PROFILES) return bad(409, `there can be ${MOST_PROFILES} profiles at most`);
      s.nextProfile = (s.nextProfile || 1) + 1;
      const made = `p${s.nextProfile}`;
      others().push({ id: made, name: next.name, admin: !!next.admin, color: next.color || PERSON_COLORS.find(c => !list.some(p => p.color === c)) || PERSON_COLORS[0],
        likedAlbums: [], likedTracks: [], plays: {}, lastPlayed: {}, prunedBefore: 0, incognito: false, theme: '', meterLook: '', coverColors: '' });
      return { status: 200, body: { ...profilesAnswer(), made } };
    }

    /** Play on a queue whose music is over: from there on it is of whoever pressed Play, all of it when it repeats.
        While it plays, a track that is picked is theirs with what follows, when one person queued it all (server/player.py _theirs, _picked). */
    function takenOver(index) {
      let theirs = s.queue.slice(s.repeat === 'all' ? 0 : index);
      if (!s.stopped) {
        if (new Set([...s.queue.slice(Math.max(0, Math.min(index, s.index))), ...theirs].map(e => chosen(e.by))).size > 1) theirs = index < s.index && chosen(s.queue[s.index].by) === who ? [s.queue[index]] : [];
      }
      if (!theirs.some(e => chosen(e.by) !== who)) return;
      theirs.forEach(e => { e.by = who; });
      s.version += 1;
    }

    // ── an album's details corrected (server/albumedits.py): over what the files say, undone with null ──
    function layEdits() {
      for (const a of ALBUMS) Object.assign(a, FILES.get(a.id), s.edits[a.id]);
      for (const t of TRACKS) {
        const from = FILES.get(t.album_id), to = s.edits[t.album_id]?.artist;
        t.title = s.titles[t.id] ?? FILE_TITLE.get(t.id);
        t.artist = to && to !== 'Various Artists' && FILE_ARTIST.get(t.id) === from.artist ? to : FILE_ARTIST.get(t.id);
      }
    }
    layEdits();

    function details(id) {
      const st = setById(id), a = st ? setAlbum(st) : albumById.get(id);
      if (!a) return null;
      const files = st ? { ...a, genre: filesGenre(st) } : FILES.get(id);
      const info = st ? null : D.albumDetail(id).info;
      const found = info && info.status === 'found' ? info : {};
      const online = {
        title: found.title, artist: found.artist, year: Number((found.first_release_date || '').slice(0, 4)) || 0,
        genre: (found.genres || []).slice(0, 3).map(g => g[0].toUpperCase() + g.slice(1)).join(', '),
      };
      return { id, set: !!st, names_missing: false,
        fields: Object.fromEntries(EDITABLE.map(f => [f, { value: a[f], files: files[f], online: online[f] || null, edited: a[f] !== files[f] }])) };
    }

    const cleanGenres = v => {
      const seen = new Map();
      for (const g of String(v).split(/[,;]/).map(x => x.trim().replace(/\s+/g, ' ')).filter(Boolean)) if (!seen.has(g.toLowerCase())) seen.set(g.toLowerCase(), g);
      return [...seen.values()].join(', ');
    };

    function saveDetails(id, body) {
      const now = details(id);
      if (!now) return { status: 404, body: { error: 'not found' } };
      const bad = error => ({ status: 400, body: { error } });
      const next = { ...s.edits[id] };
      for (const f of EDITABLE.filter(x => x in body)) {
        const files = now.fields[f].files;
        let v = body[f] === null ? files : String(body[f]).trim().replace(/\s+/g, ' ');
        if (now.set && f !== 'genre') return bad('the title, the artist and the year of a set are changed with Edit set');
        if (f === 'year') {
          if (v && !/^[1-9]\d{3}$/.test(v)) return bad('the year must have four digits');
          v = Number(v) || 0;
        }
        if (f === 'genre') v = cleanGenres(v || '');
        if ((f === 'title' || f === 'artist') && !v && files) return bad(`give the album ${f === 'title' ? 'a title' : 'an artist'}`);
        if (v === files) delete next[f];
        else next[f] = v;
      }
      s.edits[id] = next;
      layEdits();
      s.regrouped += 1;
      changed();
      return { status: 200, body: { ...albumDetail(id), looking_up: false } };
    }

    // ── an album's track titles from online (server/tracktitles.py): invented editions ──
    function editionsOf(id) {
      const st = setById(id), ours = (st ? st.discs.flatMap(d => tracksOf.get(d.id)) : tracksOf.get(id)) || [];
      const year = Number((st ? setAlbum(st) : albumById.get(id))?.year) || 2001;
      const edition = (n, more, name, off = () => 0) => {
        const titles = ours.map((t, i) => {
          const file = FILE_TITLE.get(t.id), title = name(file, i), length = t.duration + off(i);
          return { track: t.id, disc: t.disc_no || 1, no: t.track_no, old: t.title, new: title, duration: t.duration, length, fits: Math.abs(length - t.duration) <= 3, same: title === t.title };
        });
        return { id: `demo-${n}`, editions: 1, from: year, to: year, country: '', format: 'CD', track_count: ours.length, ...more,
          fits: titles.filter(t => t.fits).length, changes: titles.filter(t => !t.same).length, first: titles.slice(0, 4).map(t => t.new), titles };
      };
      return [
        edition(1, { editions: 4, to: year + 12, format: '' }, (t, i) => (i % 2 ? t : `${t} (Album Version)`)),
        edition(2, { country: 'Japan' }, (t, i) => `${t}, Part ${i + 1}`, i => (i === 3 ? -40 : 0)),
      ];
    }

    function saveTitles(id, body) {
      const bad = (error, why = '', status = 400) => ({ status, body: { error, why } });
      const ids = new Set(editionsOf(id)[0].titles.map(t => t.track));
      let put;
      if (body.undo === true) {
        put = s.titlesBefore[id];
        if (!put) return bad('there is nothing to undo');
      } else if ('files' in body) put = Object.fromEntries([...ids].filter(i => body.files === true || body.files.includes(i)).map(i => [i, '']));
      else {
        const e = editionsOf(id).find(x => x.id === body.edition);
        if (!e) return bad('Look for the titles once more', 'old', 409);
        put = Object.fromEntries(e.titles.filter(t => (body.tracks || []).includes(t.track)).map(t => [t.track, t.new]));
        if (!Object.keys(put).length) return bad('nothing to change');
      }
      if (body.undo === true) delete s.titlesBefore[id];
      else s.titlesBefore[id] = Object.fromEntries(Object.keys(put).map(i => [i, s.titles[i] || '']));
      for (const [i, title] of Object.entries(put)) {
        if (title && title !== FILE_TITLE.get(Number(i))) s.titles[i] = title;
        else delete s.titles[i];
      }
      layEdits();
      s.regrouped += 1;
      changed();
      return { status: 200, body: albumDetail(id) };
    }

    // ── sets: albums grouped by hand (server/albumsets.py) ──
    // Their id is the first album's with SET_ID added; the albums inside stay in ALBUMS, out of the lists.
    const SET_ID = 1e6;
    const inUse = () => s.sets.filter(x => !x.ungrouped);
    const setById = id => inUse().find(x => x.id === id);
    const setOf = albumId => inUse().find(x => x.discs.some(d => d.id === albumId));
    const refOf = id => `ref${id}`;
    const filesGenre = st => st.discs.map(d => albumById.get(d.id).genre).find(Boolean) || '';  // the discs' own, before the owner's

    /** The album a track's album shows as now: itself, or the set it is in. */
    function albumNow(id) {
      const st = setOf(id);
      return st ? setAlbum(st) : albumById.get(id);
    }

    /** The discs of a set, numbered: an album of two discs takes two numbers. [{ album, name, from, count }] */
    function setDiscs(st) {
      let n = 0;
      return st.discs.map(d => {
        const count = Math.max(1, new Set(tracksOf.get(d.id).map(t => t.disc_no || 0)).size);
        const out = { album: albumById.get(d.id), name: d.name || albumById.get(d.id).title, from: n + 1, count };
        n += count;
        return out;
      });
    }

    function setAlbum(st) {
      const discs = setDiscs(st);
      const list = discs.map(d => d.album);
      const cover = list.find(a => refOf(a.id) === st.cover || String(a.id) === st.cover) || list.find(a => a.art_hash);
      const formats = new Set(list.map(a => a.format));
      return {
        ...list[0], id: st.id, title: st.title, artist: st.artist, genre: s.edits[st.id]?.genre ?? filesGenre(st), year: st.year || Math.max(...list.map(a => a.year || 0)), format: formats.size === 1 ? list[0].format : 'Mixed',
        track_count: list.reduce((n, a) => n + a.track_count, 0), duration: list.reduce((n, a) => n + a.duration, 0),
        added_at: Math.max(...list.map(a => a.added_at)), art_hash: cover ? cover.art_hash : '', cover_color: cover ? cover.cover_color : '', set: true,
        ...(st.order ? { discs: 1 } : { discs: discs.reduce((n, d) => n + d.count, 0), disc_names: discs.map(d => [d.from, d.name]) }),
      };
    }

    /** The disc of a track in its set: { disc_no, disc_name }, nothing outside sets. */
    function discOf(t) {
      const st = setOf(t.album_id);
      if (!st) return {};
      if (st.order) return { disc_no: 0, disc_name: '', track_no: setTracks(st.discs.map(d => d.id), st.order).findIndex(x => x.id === t.id) + 1 };
      const d = setDiscs(st).find(x => x.album.id === t.album_id);
      const own = [...new Set(tracksOf.get(t.album_id).map(x => x.disc_no || 0))];
      return { disc_no: d.from + own.indexOf(t.disc_no || 0), disc_name: d.name };
    }

    const listed = () => [...ALBUMS.filter(a => !setOf(a.id)), ...inUse().map(setAlbum)];

    // ── a set made one disc: `order`, the ids of its tracks ──
    const fileOf = t => `${String(t.track_no || 0).padStart(2, '0')} ${t.title}.flac`;
    const setTracks = (ids, order = []) => {
      const at = t => { const i = order.indexOf(t.id); return i < 0 ? order.length : i; };
      return ids.flatMap(id => tracksOf.get(id) || []).map((t, i) => [t, i]).sort((a, b) => at(a[0]) - at(b[0]) || a[1] - b[1]).map(([t]) => t);
    };
    /** What the step shows of these albums as one disc, by the rules of shared/cases/one-disc.json: the numbers of the files and the tags are the same here. */
    function oneDisc(ids, order) {
      const chosen = setTracks(ids), some = chosen.some(t => t.disc_no), ways = {};
      const fits = keys => new Set(keys).size === chosen.length;
      if (fits(chosen.map(t => t.track_no))) ways.files = [...chosen].sort((a, b) => a.track_no - b.track_no);
      if (chosen.every(t => !!t.disc_no === some) && fits(chosen.map(t => `${t.disc_no || 0}/${t.track_no}`))) {
        ways.tags = [...chosen].sort((a, b) => (a.disc_no || 0) - (b.disc_no || 0) || a.track_no - b.track_no);
      }
      ways.albums = chosen;
      const list = order ? setTracks(ids, order) : Object.values(ways)[0];
      const from = Object.keys(ways).find(k => ways[k].every((t, i) => t === list[i])) || 'hand';
      return { merged: !!order, order_from: from, tracks: list.map((t, i) => ({
        id: t.id, ref: `t${t.id}`, title: t.title, artist: t.artist, duration: t.duration, art_hash: albumById.get(t.album_id).art_hash, file: fileOf(t),
        file_number: t.track_no, tag_disc: t.disc_no || 0, tag_number: t.track_no, disc: refOf(t.album_id), number: i + 1, missing: false })) };
    }

    const discJson = (a, name) => ({
      id: setOf(a.id) ? null : a.id, ref: refOf(a.id), name, title: a.title, artist: a.artist, year: a.year, track_count: a.track_count, duration: a.duration,
      art_hash: a.art_hash, disc_count: Math.max(1, new Set(tracksOf.get(a.id).map(t => t.disc_no || 0)).size), missing: false,
    });

    /** The likely sets of the dataset (D.SETS: { place, title, artist, year, discs: [[album id, name]] }) not grouped or refused yet. */
    function suggestions() {
      return (D.SETS || []).filter(x => !s.notSets.includes(x.place) && x.discs.every(([id]) => albumById.has(id) && !setOf(id))).map(x => ({
        place: x.place, folder: `/volume1/music/${x.place}`, title: x.title, artist: x.artist, year: x.year, album: null,
        discs: x.discs.map(([id, name]) => discJson(albumById.get(id), name)),
      }));
    }

    function setHint(id) {
      const x = suggestions().find(g => g.discs.some(d => d.id === id));
      return x ? { place: x.place, disc: x.discs.findIndex(d => d.id === id) + 1, count: x.discs.length, album: null, title: '' } : null;
    }

    function draft(ids, alone) {
      if (!ids.length || ids.some(id => !albumById.has(id) && !setById(id))) return null;
      const sets = ids.filter(setById);
      if (sets.length > 1) return { error: 'two of these are sets already: ungroup one of them first' };
      const st = setById(sets[0]);
      const others = ids.filter(id => !setById(id)).map(id => albumById.get(id));
      if (st) {
        const a = setAlbum(st);
        return { set: st.sid, title: a.title, artist: a.artist, year: a.year, genre: a.genre, cover: st.cover || '', more: [],
          discs: [...setDiscs(st).map(d => discJson(d.album, d.name)), ...others.map(x => discJson(x, x.title))],
          ...oneDisc([...st.discs.map(d => d.id), ...others.map(x => x.id)], st.order) };
      }
      const found = !alone && suggestions().find(g => (others.length === 1 ? g.discs.some(d => d.id === ids[0]) : g.discs.length === ids.length && g.discs.every(d => ids.includes(d.id))));
      if (found) return { set: '', cover: '', title: found.title, artist: found.artist, year: found.year, genre: albumById.get(ids[0]).genre, discs: found.discs, more: [], ...oneDisc(found.discs.map(d => d.id)) };
      const first = others[0];
      return { set: '', cover: '', title: first.title, artist: first.artist, year: first.year, genre: first.genre, discs: others.map(x => discJson(x, x.title)), more: [], ...oneDisc(ids) };
    }

    /** POST /api/sets...: group, change, ungroup, bring back, refuse a likely set. */
    function setsPost(path, body) {
      const err = (status, error) => ({ status, body: { error } });
      const ok = b => { changed(); s.regrouped += 1; return { status: 200, body: b }; };
      if (path === '/api/sets/refuse' || path === '/api/sets/allow') {
        s.notSets = s.notSets.filter(p => p !== body.place);
        if (path.endsWith('/refuse')) s.notSets.push(body.place);
        return ok({ ok: true });
      }
      const m = path.match(/^\/api\/sets(?:\/([0-9a-f]{32})(\/ungroup|\/restore)?)?$/);
      const st = m && m[1] ? s.sets.find(x => x.sid === m[1]) : null;
      if (!m || (m[1] && !st)) return err(404, 'this set no longer exists: open the page again');
      if (m[2] === '/restore') {
        if (st.discs.some(d => setOf(d.id))) return err(409, 'one of its discs is in another set now');
        st.ungrouped = false;
        return ok({ album: st.id });
      }
      const give = ids => {  // what was added to the set goes to its discs
        const added = (s.tags[st.id] || []).filter(t => !st.inherited.includes(t));
        for (const id of ids) s.tags[id] = [...new Set([...(s.tags[id] || []), ...added])];
      };
      if (m[2] === '/ungroup') {
        give(st.discs.map(d => d.id));
        st.ungrouped = true;
        return ok({ albums: st.discs.map(d => d.id), set: st.sid });
      }
      const title = String(body.title || '').trim();
      if (!title) return err(400, 'give the set a title');
      const discs = (Array.isArray(body.discs) ? body.discs : []).map(d => ({ id: d.id || Number(String(d.ref).slice(3)), name: String(d.name || '').trim() }));
      const one = typeof body.merged === 'boolean' ? body.merged : !!(st && st.order);
      if (discs.length < (one ? 1 : 2)) return err(400, 'a set has 2 to 100 discs');
      if (discs.some(d => !albumById.has(d.id) || (setOf(d.id) && setOf(d.id) !== st))) return err(409, 'an album of this set is no longer in the library: open the page again');
      const values = { title, artist: String(body.artist || '').trim() || 'Various Artists', year: Number(body.year) || 0, cover: String(body.cover || ''), discs };
      const told = Array.isArray(body.tracks) ? body.tracks.map(t => t.id || Number(String(t.ref).slice(1))) : (st && st.order) || oneDisc(discs.map(d => d.id)).tracks.map(t => t.id);
      values.order = one ? setTracks(discs.map(d => d.id), told).map(t => t.id) : null;
      const ids = discs.map(d => d.id);
      const setGenre = setId => { if (typeof body.genre === 'string') saveDetails(setId, { genre: body.genre }); };
      if (st) {
        give(st.discs.map(d => d.id).filter(id => !ids.includes(id)));
        Object.assign(st, values);
        setGenre(st.id);
        return ok({ album: st.id });
      }
      const inherited = [...new Set(ids.flatMap(id => s.tags[id] || []))];
      let id = SET_ID + ids[0];
      while (s.sets.some(x => x.id === id)) id += SET_ID;
      s.sets.push({ id, sid: String(id).padStart(32, '0'), ungrouped: false, inherited, ...values });
      s.tags[id] = [...inherited];
      for (const { likedAlbums: liked } of profiles().map(p => mine(p.id))) if (ids.some(x => liked.includes(x)) && !liked.includes(id)) liked.push(id);
      setGenre(id);
      return ok({ album: id });
    }

    // ── podcasts (server/podcasts.py): invented ones, and no other site is asked ──
    const EPISODES = 100000000000, PODCAST_PAGE = 50, PODCASTS = [...(D.PODCASTS || []), ...(D.PODCAST_FOUND ? [D.PODCAST_FOUND] : [])];
    const episodeOf = new Map(PODCASTS.flatMap(p => p.episodes.map(([title, days, duration, notes, short_title = title], i) => {
      const id = EPISODES + p.id * 1000 + p.episodes.length - i;  // a newer one has a higher number
      return [id, { id, kind: 'episode', podcast: p.id, title, short_title, duration, notes, published: D.NOW - days * 86400, of: p }];
    })));
    const isEpisode = id => episodeOf.has(id);
    /** What a line of the queue is: a track of the library, or an episode. */
    const playable = id => trackById.get(id) || episodeOf.get(id);

    /** What this person follows, and how far they got: { follows, places: { number: { position, played, changed } }, since }. */
    function podcastsOf(id = who) {
      const theirs = mine(id);
      if (!theirs.podcasts) {
        const first = id === MAIN, places = {};
        if (first) {
          for (const [podcast, n, got] of D.PODCAST_PLACES || []) {
            const e = [...episodeOf.values()].filter(x => x.podcast === podcast)[n];
            places[e.id] = { position: got === true ? 0 : got, played: got === true, changed: D.NOW - podcast * 86400 };
          }
        }
        theirs.podcasts = { follows: first ? (D.PODCASTS || []).map(p => p.id) : [], places, since: first ? { 1: D.NOW - 20 * 86400, 2: D.NOW - 40 * 86400, 3: D.NOW - 10 * 86400, 4: D.NOW - 90 * 86400 } : {} };
      }
      return theirs.podcasts;
    }

    // as server/podcasts.py over and goes_on_at: shared/cases/podcasts.json
    const episodeOver = (position, duration) => duration > 0 && duration - position <= (duration >= 300 ? 60 : 5);
    const goesOnAt = (position, played) => (played ? 0 : Math.max(0, position - 5));
    const beginsAt = (id, by) => {
      const at = isEpisode(id) && podcastsOf(by).places[id];
      return at ? goesOnAt(at.position, at.played) : 0;
    };

    /** How far the episode that plays got, for whoever it plays for. */
    function keepPlace(at = position()) {
      const l = s.listen, e = l && episodeOf.get(l.track);
      if (!e || l.quiet || !podcastsOf(l.by).follows.includes(e.podcast)) return;
      const ended = episodeOver(at, e.duration), before = podcastsOf(l.by).places[e.id];
      if (before?.played && before.changed > l.since) return;  // said by hand since
      podcastsOf(l.by).places[e.id] = { position: ended ? 0 : Math.round(at * 10) / 10, played: ended, changed: now() };
      l.since = now();
    }

    /** What its file is: known once somebody listened to it, whoever that was. Here: all but the oldest one. */
    const soundOf = e => e.id % 1000 !== 1 ? { codec: 'mp3', bitrate: 128, sample_rate: 44100, bits: 0 } : { codec: '', bitrate: 0, sample_rate: 0, bits: 0 };

    function episodeJson(e) {
      const { places, since } = podcastsOf(), at = places[e.id];
      return { id: e.id, podcast: e.podcast, title: e.title, short_title: e.short_title, published: e.published, duration: e.duration, position: at?.position || 0, played: !!at?.played,
        new: !at && e.published > (since[e.podcast] ?? 0), gone: false, liked: !!likedOf()[e.id], bookmarks: marksOf().filter(m => m.episode === e.id).length, ...soundOf(e) };
    }
    /** The bookmarks of a profile; one that was taken away keeps its id, and nothing else. */
    const marksOf = (id = who) => (podcastsOf(id).marks ||= []);
    /** Another number after each change (server/podcastmarks.py, turn). */
    const marksTurn = id => [...JSON.stringify(marksOf().filter(m => m.episode === id))].reduce((n, ch) => (n * 31 + ch.charCodeAt(0)) % 4294967291, 0) * !!marksOf().some(m => m.episode === id);
    const markOut = ({ id, episode, position, color, comment }) => ({ id, episode, position, color, comment });
    const MARK_COLORS = ['', 'yellow', 'green', 'blue', 'pink'];

    function bookmark(body) {
      const no = { status: 404, body: { error: 'not found' } }, bad = error => ({ status: 400, body: { error } }), marks = marksOf();
      if (!/^[A-Za-z0-9]{32}$/.test(body.id)) return bad('id has 32 letters and digits');
      const old = marks.find(m => m.id === body.id);
      if (body.gone === true) {
        if (old) marks.splice(marks.indexOf(old), 1);
        marks.push({ id: body.id, episode: 0 });  // one that is not known too: what makes it may come later
        return ok({ id: body.id, gone: true });
      }
      if (!s.podcastsOn) return podcastsOff();
      if (body.color != null && !MARK_COLORS.includes(body.color)) return bad('There is no such color');
      if (body.comment != null && typeof body.comment !== 'string') return bad('comment is text');
      const comment = body.comment?.trim();
      if (comment && [...comment].length > 200) return bad('The text is too long: 200 characters at most');
      if (old && !old.episode) return ok({ id: old.id, gone: true });
      const e = episodeOf.get(old ? old.episode : body.episode);
      if (!e || !podcastsOf().follows.includes(e.podcast) || (!old && !('position' in body))) return no;
      if (!old && !(Number.isFinite(body.position) && body.position >= 0 && body.position <= 360000)) return bad('position is a number of seconds');
      if (!old && marks.filter(m => m.episode === e.id).length >= 200) return bad('This episode has 200 bookmarks already');
      const mark = old || { id: body.id, episode: e.id, position: Math.round(body.position * 10) / 10, color: '', comment: '', added: now() };
      if (!old) marks.push(mark);
      Object.assign(mark, body.color != null ? { color: body.color } : {}, comment != null ? { comment } : {});
      return ok(markOut(mark));
    }
    /** The episodes that a profile likes: a number -> when. */
    const likedOf = (id = who) => (podcastsOf(id).likes ||= {});

    const episodesOf = p => [...episodeOf.values()].filter(e => e.podcast === p.id);
    function podcastBrief(p) {
      const list = episodesOf(p).map(episodeJson);
      return { id: p.id, title: p.title, author: p.author, art_hash: p.art_hash, episodes: list.length, new: list.filter(e => e.new).length, latest: Math.max(...list.map(e => e.published)), trouble: !!p.trouble };
    }

    const podcastsOff = () => ({ status: 404, body: { error: 'Podcasts are turned off (Settings > Experimental)' } });

    /** Podcasts were turned off: what plays of one ends, and none waits in the queue. */
    function noEpisodes() {
      const here = isEpisode(s.queue[s.index]?.track);
      const before = s.queue.slice(0, Math.max(0, s.index)).filter(q => !isEpisode(q.track)).length;
      if (here) {
        closeListen('stopped');
        Object.assign(s, { playing: false, stopped: true, posBase: 0, sleep: null });
      }
      s.queue = s.queue.filter(q => !isEpisode(q.track));
      s.index = s.queue.length ? Math.min(before, s.queue.length - 1) : -1;
      s.version++;
    }

    function podcastsGet(path, params) {
      if (!s.podcastsOn) return podcastsOff();
      tick();
      if (s.playing) keepPlace();
      const { follows, places } = podcastsOf(), m = path.match(/^\/api\/podcasts(?:\/(episodes\/)?(\d{1,15}))?$/);
      const no = { status: 404, body: { error: 'not found' } };
      if (path === '/api/podcasts/liked') {
        const start = Number(params.get('start')) || 0, likes = likedOf(), list = Object.keys(likes).map(Number).filter(id => podcastsOf().follows.includes(episodeOf.get(id).podcast)).sort((a, b) => likes[b] - likes[a] || b - a);
        return ok({ total: list.length, items: list.slice(start, start + PODCAST_PAGE).map(id => { const e = episodeOf.get(id); return { ...episodeJson(e), podcast_title: e.of.title, art_hash: e.of.art_hash }; }), more: list.length > start + PODCAST_PAGE });
      }
      if (path === '/api/podcasts/bookmarks') {  // `bookmarks_all` in /api/hello, which this one does not say: server-kotlin/shared/bookmarks_all.md
        const start = Number(params.get('start')) || 0, marks = marksOf(), list = marks.filter(x => x.episode && follows.includes(episodeOf.get(x.episode).podcast)).sort((a, b) => b.added - a.added || marks.indexOf(b) - marks.indexOf(a));
        const item = e => ({ ...episodeJson(e), podcast_title: e.of.title, art_hash: e.of.art_hash });
        return ok({ total: list.length, items: list.slice(start, start + PODCAST_PAGE).map(x => ({ ...markOut(x), added: x.added, item: item(episodeOf.get(x.episode)) })), more: list.length > start + PODCAST_PAGE });
      }
      if (!m) return no;
      if (!m[2]) {
        const on = Object.keys(places).map(Number).filter(id => places[id].position > 0 && !places[id].played && follows.includes(episodeOf.get(id)?.podcast)).sort((a, b) => places[b].changed - places[a].changed)[0];
        return ok({ podcasts: PODCASTS.filter(p => follows.includes(p.id)).map(podcastBrief).sort((a, b) => a.title.localeCompare(b.title)), go_on: on ? episodeJson(episodeOf.get(on)) : null });
      }
      if (m[1]) {
        const e = episodeOf.get(Number(m[2]));
        return e && follows.includes(e.podcast) ? ok({ ...episodeJson(e), marks: marksOf().filter(m => m.episode === e.id).sort((a, b) => a.position - b.position).map(markOut), notes: e.notes, links: [{ url: `https://${e.of.host}/`, host: e.of.host }] }) : no;
      }
      const p = PODCASTS.find(x => x.id === Number(m[2]) && follows.includes(x.id));
      if (!p) return no;
      const start = Number(params.get('start')) || 0, list = episodesOf(p).map(episodeJson).filter(e => params.get('new') !== '1' || e.new);
      return ok({ ...podcastBrief(p), about: p.about, host: p.host, feed: `https://${p.host}/feed`, items: list.slice(start, start + PODCAST_PAGE), more: list.length > start + PODCAST_PAGE });
    }

    function podcastsPost(path, body) {
      if (path === '/api/podcasts/bookmark') return bookmark(body);
      if (!s.podcastsOn) return podcastsOff();
      const mineNow = podcastsOf(), follow = id => { if (!mineNow.follows.includes(id)) mineNow.follows.push(id); changed(); };
      const m = path.match(/^\/api\/podcasts\/(?:(look|add|check)|(\d{1,15})\/(remove|restore)|episodes\/(\d{1,15}))$/);
      const no = { status: 404, body: { error: 'not found' } }, bad = error => ({ status: 400, body: { error } });
      if (!m) return no;
      if (m[1] === 'check') return ok({ ok: true });
      if (m[1]) {
        const p = D.PODCAST_FOUND;
        if (m[1] === 'look') {
          if (!/\S\.\S/.test(body.link || '') || /nothing/.test(body.link)) return { status: 404, body: { error: 'no podcast was found at this address' } };
          const { title, author, art_hash, episodes } = podcastBrief(p);
          return ok({ found: 'demo', title, author, art_hash, episodes, about: p.about });
        }
        if (body.found !== 'demo') return { status: 410, body: { error: 'look at the link again first' } };
        mineNow.since[p.id] ??= Math.max(...episodesOf(p).map(e => e.published)) - 1;  // its newest one is new
        follow(p.id);
        return ok(podcastBrief(p));
      }
      if (m[2]) {
        const p = PODCASTS.find(x => x.id === Number(m[2]));
        if (!p || (m[3] === 'remove' && !mineNow.follows.includes(p.id))) return no;
        if (m[3] === 'restore') { follow(p.id); return ok(podcastBrief(p)); }
        mineNow.follows = mineNow.follows.filter(id => id !== p.id);
        changed();
        return ok({ ok: true });
      }
      const e = episodeOf.get(Number(m[4]));
      if (!e || !mineNow.follows.includes(e.podcast)) return no;
      if (typeof body.played !== 'boolean') return bad('played is true or false');
      mineNow.places[e.id] = { position: 0, played: body.played, changed: now() };
      changed();
      return podcastsGet(path, new URLSearchParams());
    }

    // ── the simulated device ──────────────────────────────
    const now = () => clock() / 1000;
    const current = () => (s.index >= 0 && s.index < s.queue.length ? playable(s.queue[s.index].track) : null);
    const position = () => (s.playing ? s.posBase + (now() - s.posAt) : s.posBase);

    /** What this profile listened to: the dataset's history is the first one's. */
    function allHistory(id = who) {
      const visit = s.history.map((h, i) => listen(h, BASE.length + i + 1)).filter(h => chosen(h.by) === id);  // rows already carry their id
      return (id === MAIN ? BASE : []).concat(visit).filter(h => h.id > mine(id).prunedBefore);
    }

    /** Close the open listen: finished at the end of the track, else `outcome` (skipped, stopped). */
    function closeListen(outcome, at = position()) {
      const l = s.listen;
      keepPlace(at);
      s.listen = null;
      if (!l || l.quiet) return;
      const by = chosen(l.by);
      const t = trackById.get(l.track);
      if (!t) return;
      const end = Math.min(at, t.duration);
      if (end >= t.duration - 5) outcome = 'finished';
      const heard = Math.max(0, end - l.from);
      if (outcome === 'skipped' && heard < 5) return;  // only passed through (Back, Next pressed quickly): not a listen
      const row = { id: BASE.length + s.nextListen++, track: t.id, started_at: l.started_at, ended_at: Math.floor(now()),
        position: Math.round(end), listened: Math.round(heard), outcome, counted: counts(t, heard), by, on: D.RENDERERS.renderers.find(r => r.udn === s.selected)?.name };
      s.history.push(row);
      if (s.history.length > 3000) s.history.splice(0, s.history.length - 3000);
      if (row.counted) {
        const theirs = mine(by);
        theirs.plays[t.id] = (theirs.plays[t.id] || 0) + 1;
        theirs.lastPlayed[t.id] = now();
      }
      prune();
    }

    function prune() {
      if (!s.historyLimit) return;
      const keep = Math.floor(s.historyLimit * 1e6 / ROW_BYTES);
      for (const { id } of profiles()) {  // each one's own history has the size
        const all = allHistory(id);
        if (all.length > keep) mine(id).prunedBefore = all[all.length - keep - 1].id;
      }
    }

    /** `pos`: null for the start of a track, or an episode's place. */
    function startAt(index, pos = null) {
      s.station = null;
      if (s.listen) closeListen('skipped');
      s.index = index;
      pos ??= beginsAt(s.queue[index]?.track, chosen(s.queue[index]?.by));
      s.posBase = pos;
      s.posAt = now();
      s.playing = true;
      s.stopped = s.ended = false;
      const t = current();
      const by = chosen(s.queue[index]?.by);  // it counts for who put it in the queue
      s.listen = t ? { track: t.id, started_at: Math.floor(now()), since: now(), from: pos, by, quiet: mine(by).incognito || !!s.queue[index].uncounted } : null;
      changed();
    }

    /** What plays after the current track (server/player.py _next_pos): the next, the first again (repeat all), the
     *  same one (repeat one), or null at the end. */
    function nextIndex(sleep = true) {
      if (s.index < 0 || s.index >= s.queue.length) return null;
      if (sleep && sleepsHere()) return null;
      if (s.repeat === 'one' && !isEpisode(s.queue[s.index].track)) return s.index;
      if (s.index + 1 < s.queue.length) return s.index + 1;
      return overAgain();
    }

    /** Where the queue begins again when it repeats (server/player.py _over_again). Episodes alone do not. */
    function overAgain() {
      return !s.queue.some(e => !isEpisode(e.track)) || (s.repeat || 'off') === 'off' || (s.repeat === 'one' && isEpisode(current()?.id)) ? null : 0;
    }

    /** The sleep timer stops the music after this track (server/sleeptimer.py ends_here). */
    function sleepsHere() {
      if (!s.sleep?.after) return false;
      if (s.sleep.after === 'track' || s.repeat === 'one') return true;
      const a = playable(s.queue[s.index].track), b = s.queue[s.index + 1] && playable(s.queue[s.index + 1].track);
      return !b || isEpisode(a.id) || isEpisode(b.id) || albumNow(a.album_id).id !== albumNow(b.album_id).id;
    }

    /** The music pauses, its place kept, and the device sleeps. */
    function fallAsleep(udn) {
      if (udn === s.selected) {
        if (s.playing) { s.posBase = position(); s.playing = false; }
        s.sleep = null;
      }
      s.asleep = { ...(s.asleep || {}), [udn]: true };
      changed();
    }

    /** Move the clock on: finished tracks are counted and the next one starts (gapless, as on the real device). */
    function tick() {
      let t = current();
      while (s.playing && t && position() >= t.duration) {
        const over = position() - t.duration;
        closeListen('finished', t.duration);
        const nxt = nextIndex();
        if (nxt !== null) {
          s.index = nxt;
          s.posBase = isEpisode(s.queue[nxt].track) ? beginsAt(s.queue[nxt].track, chosen(s.queue[nxt].by)) : over;
          s.posAt = now();
          const by = chosen(s.queue[nxt].by);
          s.listen = { track: current().id, started_at: Math.floor(now() - over), since: now(), from: 0, by, quiet: mine(by).incognito || !!s.queue[nxt].uncounted };
        } else {
          const slept = sleepsHere(), then = nextIndex(false);
          s.playing = false;
          s.stopped = s.ended = true;
          s.posBase = 0;
          if (slept && then !== null) { s.index = then; s.ended = false; s.version += 1; }  // Play goes on with what follows
          if (slept) fallAsleep(s.selected);
        }
        changed();
        t = current();
      }
      if (s.sleep?.at && now() >= s.sleep.at) fallAsleep(s.selected);
    }

    function renderers() {
      return {
        renderers: D.RENDERERS.renderers.map(r => ({ ...r, rooms: [], selected: r.udn === s.selected, last_seen: now(), max_volume: s.maxVolume[r.udn] ?? 100, meters: meterSettings(r.udn), levelling: !!(s.levelling || {})[r.udn], idle_sleep: (s.idleSleep || {})[r.udn] ?? 20,
          power: (s.asleep || {})[r.udn] ? 'standby' : 'on', playing: r.udn === s.selected && !!s.playing })),
        selected: s.selected, queue_mode: s.queueMode === 'shared' ? 'shared' : 'device', queue_auto: s.queueMode === 'auto', searching: false, last_search: now(), filter: '', listener_error: '',
      };
    }

    /** Choose another device. Music that plays goes along (in 'shared' mode the queue always does); otherwise each
     * device keeps its own queue. The demo is one page: only the device it shows can be playing. */
    function choose(udn) {
      tick();
      if (udn === s.selected) return;
      const zones = s.zones || {};
      if (!(s.queueMode === 'shared' || (s.playing && current()))) {
        if (s.listen) closeListen('stopped');
        zones[s.selected] = { queue: s.queue, index: s.index, posBase: s.playing ? position() : s.posBase, cursor: s.cursor };
        const z = zones[udn] || { queue: [], index: -1, posBase: 0, cursor: null };
        delete zones[udn];
        Object.assign(s, { queue: z.queue, index: z.index, posBase: z.posBase, posAt: now(), cursor: z.cursor, playing: false, stopped: false, ended: false });
      } else {
        delete zones[udn];  // its own queue is replaced by the one that comes along
      }
      s.zones = zones;
      s.selected = udn;
      s.version += 1;
    }

    function meterSettings(udn) {
      const saved = (s.meters || {})[udn] || {};
      return { delay_ms: saved.delay_ms ?? 0, power_w: saved.power_w || 150, sensitivity: saved.sensitivity ?? 100 };  // the meters ignore the volume, as on the server
    }

    /** The pretend devices tell their volume in dB like the Evo (StreamMagic volume_db): a gain from the level. */
    const volumeDb = v => (v > 0 ? Math.round(20 * Math.log10(v / 100) * 10) / 10 : -120);

    // ── radio (server-kotlin/shared/radio.md): invented stations, and no sound ──
    const stationsOf = () => (s.stations ||= [[1, 'Kettle Wave', 'aac', 192, ''], [2, 'Morning Ferry', 'mp3', 320, '?listener=demo'], [3, 'Night Tower', 'mp3', 128, ''], [4, 'Radio Example', 'aac', 192, '']]
      .map(([id, name, codec, kbps, rest]) => ({ id, name, codec, kbps, art_hash: '', address: `https://radio.example/${name.toLowerCase().replace(' ', '-')}.${codec}${rest}` })));
    const stationJson = x => ({ id: x.id, name: x.name, codec: x.codec, kbps: x.kbps, art_hash: x.art_hash, away: !x.address.includes('?'), ...(admin().may ? { address: x.address } : {}) });
    const stations = () => [...stationsOf()].sort((a, b) => a.name.localeCompare(b.name)).map(stationJson);

    function radioPost(path, body) {
      const bad = (status, error) => ({ status, body: { error } }), done = (more = {}) => ({ status: 200, body: { stations: stations(), ...more } });
      const m = path.match(/^\/api\/radio\/(?:(look|add)|(\d+)\/(edit|image|remove))$/);
      if (!m || !s.radioOn) return bad(404, 'not found');
      const all = stationsOf(), name = typeof body.name === 'string' ? body.name.trim() : '';
      if (m[1] === 'look') {
        const link = String(body.link || '').trim().replace(/^http:/, 'https:');
        if (!/^https:\/\/[^/:]+\//.test(link)) return bad(400, 'Only addresses that begin with https and have no number after the name can be played.');
        if (!/\.(aac|mp3|m3u|pls)\b/.test(link)) return bad(502, 'This is a web page, not a stream. Look for the address of the stream on it.');
        s.radioFound = { found: `demo-${now()}`, address: link, codec: /\.mp3/.test(link) ? 'mp3' : 'aac', kbps: 192 };
        return { status: 200, body: { found: s.radioFound.found, name: 'Radio Example', codec: s.radioFound.codec, kbps: 192, away: !link.includes('?'), known: all.some(x => x.address === link) } };
      }
      const found = body.found === undefined ? null : s.radioFound?.found === body.found ? s.radioFound : undefined;
      if (found === undefined || (m[1] === 'add' && !found)) return bad(410, 'That was a while ago: check the address again');
      const one = all.find(x => x.id === Number(m[2]));
      if (m[1] !== 'add' && !one) return m[3] === 'remove' ? done() : bad(404, 'not found');
      if (m[3] === 'remove') {
        if (s.station === one.id) s.station = null;
        s.stations = all.filter(x => x !== one);
        return done();
      }
      if (m[3] === 'image') return done();  // the demo keeps no pictures
      if (!name) return bad(400, 'A station needs a name');
      if (found && all.some(x => x.address === found.address && x !== one)) return bad(409, 'You have this station already');
      if (m[3] === 'edit') {
        Object.assign(one, { name }, found ? { address: found.address, codec: found.codec, kbps: found.kbps } : {}, body.image === false ? { art_hash: '' } : {});
        return done();
      }
      const id = Math.max(0, ...all.map(x => x.id)) + 1;
      all.push({ id, name, codec: found.codec, kbps: found.kbps, art_hash: '', address: found.address });
      return done({ id });
    }

    /** What plays: our queue, or a station, which is another source for it. */
    function playerState() {
      const now_ = queueState(), on = s.station && stationsOf().find(x => x.id === s.station);
      if (!on) return now_;
      const quality = `${on.codec.toUpperCase()} ${on.kbps} kbit/s`;
      return { ...now_, transport: 'PLAYING', playing: true, external: true, track: null, by: '', position: 0, has_next: false, has_previous: false,
        now: { title: on.name, artist: '', album: '', source: 'Radio', duration: 0, encoding: quality, state: 'play', art: '' },
        station: { id: on.id, name: on.name, codec: on.codec, kbps: on.kbps, art_hash: on.art_hash, song: '' } };
    }

    function queueState() {
      tick();
      jamNow();
      const dev = renderers().renderers.find(r => r.selected) || null;
      const t = s.stopped ? null : current();
      const a = !t ? null : isEpisode(t.id) ? { id: 0, title: t.of.title, art_hash: t.of.art_hash, cover_color: t.of.cover_color } : albumNow(t.album_id);
      return {
        library_turn: s.regrouped + (s.tagged || 0) + 1, choices_turn: [...JSON.stringify([look(), profiles(), admin().pin])].reduce((n, ch) => (n * 31 + ch.charCodeAt(0)) % 4294967291, 7), labels_turn: 1 + (s.labelsTurn || 0), scan: null,
        zone: s.selected,
        renderer: dev,
        transport: !t ? 'STOPPED' : s.playing ? 'PLAYING' : 'PAUSED_PLAYBACK',
        playing: !!t && s.playing,
        external: false,
        incognito: !!mine().incognito,
        profile: who, likes: [],
        by: t ? chosen(s.queue[s.index].by) : '',
        now: null,
        track: t && { id: t.id, title: t.title, artist: t.artist || a.title, album: a.title, album_id: a.id, art_hash: a.art_hash, cover_color: a.cover_color, duration: t.duration, liked: isEpisode(t.id) ? !!likedOf()[t.id] : mine().likedTracks.includes(t.id),
          ...(lyricsOf(t.id) ? { lyrics: lyricsOf(t.id) } : {}),
          ...(isEpisode(t.id) ? { kind: 'episode', podcast: t.podcast, short_title: t.short_title, published: t.published, waveform: true, waveform_part: 0, meters: true, meters_coming: false, marks_turn: marksTurn(t.id), ...soundOf(t) } : {}) },
        position: t ? Math.floor(position()) : 0,
        index: s.index,
        queue_length: s.queue.length,
        queue_version: s.version,
        has_next: s.index + 1 < s.queue.length || overAgain() !== null,
        repeat: s.repeat || 'off',
        shuffle: !!s.shuffle,
        has_previous: s.index > 0 || allHistory().length > 0,
        volume: s.volume,
        can_volume: !!dev && dev.power !== 'standby',
        max_volume: dev ? dev.max_volume : 100,
        volume_db: dev ? volumeDb(s.volume) : null,
        meters: meterSettings(dev ? dev.udn : ''),
        // album gain (server/loudness.py): invented per album here, -4.5 to +3.5 dB
        levelling: dev && (s.levelling || {})[dev.udn]
          ? { on: true, gain_db: t ? ((a.id * 37) % 9) - 4.5 : null, status: t ? 'ready' : 'off' }
          : { on: false, gain_db: null, status: 'off' },
        // the precise position (server/player.py PositionClock): exact here, the demo is its own clock
        clock: t && s.playing ? { position: Math.round(position() * 1000) / 1000, at: now(), spread: 0 } : null,
        server_time: now(),
        connected: !!dev && dev.power !== 'standby',
        standby: !!dev && dev.power === 'standby',
        can_sleep: !!dev,
        sleep: s.sleep ? { after: s.sleep.after, left: s.sleep.at ? Math.max(0, Math.round(s.sleep.at - now())) : null } : null,
        error: '',
      };
    }

    function queueView() {
      tick();
      const jam = jamNow();
      return {
        index: s.index, version: s.version,
        items: s.queue.map((e, pos) => {
          const t = playable(e.track);
          if (isEpisode(t.id)) return { pos, entry: e.entry, id: t.id, kind: 'episode', podcast: t.podcast, title: t.title, short_title: t.short_title, published: t.published, artist: t.of.title, duration: t.duration, album_id: 0, album: t.of.title, art_hash: t.of.art_hash, disc_no: null, disc_name: '', ...soundOf(t), by: chosen(e.by), current: pos === s.index,
            ...(chosen(e.by) === who ? { position: podcastsOf().places[t.id]?.position || 0, played: !!podcastsOf().places[t.id]?.played } : {}) };
          const a = albumNow(t.album_id);
          return { pos, entry: e.entry, id: t.id, title: t.title, artist: t.artist, duration: t.duration, album_id: a.id, album: a.title, art_hash: a.art_hash, ...discOf(t), by: chosen(e.by), current: pos === s.index, ...(jam && e.guest ? { guest: e.guest } : {}) };
        }),
      };
    }

    const entries = ids => ids.filter(canQueue).map(id => ({ entry: s.nextEntry++, track: id, by: who }));
    /** With episodes among them it is said how many of what was asked for are not there; none at all: 404. */
    function missingOf(ids, asked) {
      if (asked.playlist !== undefined || !ids.some(isEpisode)) return {};
      if (!ids.some(canQueue)) throw new Gone('not found');
      return { missing: ids.filter(id => !canQueue(id)).length };
    }
    class Gone extends Error {}
    const albumTrackIds = id => setById(id)?.order || (setById(id)?.discs.map(d => d.id) || [id]).flatMap(x => (tracksOf.get(x) || []).map(t => t.id));

    function edited() {
      if (s.jam) inTurns();  // after every change, as server/player.py _edited
      s.version += 1;
      changed();
      return playerState();
    }

    class Conflict extends Error {}

    /** Where the track is that a tap was about: `entry`, its lasting number, goes before the place (server/player.py _place). */
    function placeOf(body) {
      if (!body.entry) return Number(body.pos);
      const at = s.queue.findIndex(e => e.entry === Number(body.entry));
      if (at < 0) throw new Conflict('this track is no longer in the queue');
      return at;
    }

    function command(cmd, body) {
      tick();
      if (!s.selected && cmd !== 'volume') throw new Conflict('Choose a device first');
      if (['play', 'resume', 'next', 'previous', 'queue/jump'].includes(cmd) && s.asleep?.[s.selected]) s.asleep = { ...s.asleep, [s.selected]: false };  // it wakes up
      switch (cmd) {
        case 'play': {
          if (body.station !== undefined) {
            const on = s.radioOn && stationsOf().find(x => x.id === Number(body.station));
            if (!on) throw new Gone('not found');
            keepPlace();
            s.posBase = position();
            s.playing = false;  // the queue waits
            s.station = on.id;
            changed();
            return playerState();
          }
          if (body.episode !== undefined) {
            const e = episodeOf.get(Number(body.episode));
            if (!s.podcastsOn || !e || !podcastsOf().follows.includes(e.podcast)) throw new Error('not found');
            if (s.listen) closeListen('stopped');  // its place, when it is this one
            Object.assign(s, { queue: [{ entry: s.nextEntry++, track: e.id, by: who }], cursor: null, version: s.version + 1 });
            startAt(0, Number.isFinite(body.at) ? Math.max(0, Math.min(body.at, e.duration - 1)) : body.from_start ? 0 : null);
            return playerState();
          }
          const list = body.playlist !== undefined ? playlistToPlay(body.playlist, body.item) : null;
          const ids = list ? list.ids : body.album_id !== undefined ? albumTrackIds(Number(body.album_id)) : (body.track_ids || []).map(Number);
          const missing = missingOf(ids, body);
          const theirs = jamNow() ? s.queue.slice(s.index + 1).filter(q => q.guest) : [];  // of the guests of a jam: they stay
          s.queue = entries(ids);
          s.cursor = null;
          let index = list ? list.start : Number(body.index || 0);
          if (!list && body.track_id !== undefined) index = Math.max(0, ids.indexOf(Number(body.track_id)));
          index = Math.max(0, Math.min(ids.slice(0, index).filter(canQueue).length, s.queue.length - 1));  // that one is left out: the next one there
          if (s.queue.length && (s.shuffle || (list && body.shuffle === true))) {  // the track asked for first, or any of them, the others after it in a random order
            s.original = s.queue.map(q => q.entry);
            s.shuffle = true;
            const first = s.queue.splice(list && body.shuffle === true && (body.item ?? null) === null ? Math.floor(Math.random() * s.queue.length) : index, 1);
            for (let i = s.queue.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [s.queue[i], s.queue[j]] = [s.queue[j], s.queue[i]]; }
            s.queue.unshift(...first);
            index = 0;
          }
          s.version += 1;
          startAt(index);
          if (theirs.length) { s.queue.push(...theirs); inTurns(); }
          return { ...playerState(), ...missing };
        }
        case 'pause':
          if (s.station) { s.station = null; changed(); return playerState(); }  // a live stream has no pause
          keepPlace();
          s.posBase = position();
          s.playing = false;
          changed();
          return playerState();
        case 'resume':
          if (s.ended) {  // what was added after the end, or the queue from its start
            const from = nextIndex() ?? 0;
            takenOver(from);
            startAt(from);
          } else if (s.stopped) {
            const from = Math.max(0, s.index), at = resumePoint(current(), chosen(s.queue[from]?.by));  // where it stopped for the one it played for
            takenOver(from);
            startAt(from, at);
          }
          else if (!s.playing) {
            Object.assign(s, { posAt: now(), playing: true });
            const t = current(), by = chosen(s.queue[s.index]?.by);
            if (t) s.listen ||= { track: t.id, started_at: Math.floor(now()), since: now(), from: s.posBase, by, quiet: mine(by).incognito };  // the queue of a first visit
            changed();
          }
          return playerState();
        case 'sleep': {  // server/sleeptimer.py
          if (s.asleep?.[s.selected] && (body.minutes || body.after)) throw new Conflict('The device is asleep already');
          if (body.after && !['track', 'album'].includes(body.after)) throw new Error('after must be one of track, album');
          if (body.minutes && !(body.minutes >= 1 && body.minutes <= 720)) throw new Error('minutes must be between 1 and 720');
          s.sleep = body.after ? { after: body.after, at: null } : body.minutes ? { after: '', at: now() + body.minutes * 60 } : null;
          changed();
          return playerState();
        }
        case 'incognito':  // nothing recorded while it is on; the track playing then is not recorded either
          mine().incognito = !!body.on;
          if (body.on && s.listen && !s.listen.quiet && chosen(s.listen.by) === who) {
            const l = s.listen;
            closeListen('stopped');
            s.listen = { ...l, quiet: true };
          }
          changed();
          return playerState();
        case 'stop':
          if (s.station) { s.station = null; changed(); return playerState(); }
          closeListen('stopped');
          s.playing = false;
          s.stopped = true;
          s.posBase = 0;
          changed();
          return playerState();
        case 'next':
          { const to = s.index + 1 < s.queue.length ? s.index + 1 : overAgain(); if (to === null) throw new Conflict('end of the queue'); takenOver(to); startAt(to); }
          return playerState();
        case 'repeat':
          if (!['off', 'all', 'one'].includes(body.mode)) throw new Conflict('repeat must be one of off, all, one');
          if (jamNow()) throw new Conflict('everybody takes turns now: repeat is off');
          s.repeat = body.mode;
          changed();
          return playerState();
        case 'shuffle': {  // the tracks after the current one in a random order; off: the order back
          const on = !!body.on;
          if (on === !!s.shuffle) return playerState();
          if (jamNow()) throw new Conflict('everybody takes turns now: shuffle is off');
          const cur = s.queue[s.index]?.entry;
          if (on) {
            s.original = s.queue.map(q => q.entry);
            const rest = s.queue.slice(s.index + 1);
            for (let i = rest.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [rest[i], rest[j]] = [rest[j], rest[i]]; }
            s.queue = [...s.queue.slice(0, s.index + 1), ...rest];
          } else {
            const rank = new Map((s.original || []).map((e, i) => [e, i]));
            s.queue = [...s.queue].sort((x, y) => (rank.get(x.entry) ?? 1e9) - (rank.get(y.entry) ?? 1e9));
            s.original = null;
            if (cur !== undefined) s.index = s.queue.findIndex(q => q.entry === cur);
          }
          s.shuffle = on;
          s.version += 1;
          changed();
          return playerState();
        }
        case 'previous': {
          if (position() > 3 && current()) startAt(s.index, 0);
          else if (s.index > 0) { takenOver(s.index - 1); startAt(s.index - 1); }
          else {
            // the start of the queue: on into the history, one listen further back on each press
            const cur = current()?.id;
            const h = allHistory().reverse().find(x => (s.cursor === null || x.id < s.cursor) && x.track !== cur);
            if (!h) {
              if (current()) startAt(s.index, 0);
              return playerState();
            }
            const before = { entry: s.nextEntry++, track: h.track, by: who };
            besideCurrent([before], false);
            s.queue.unshift(before);
            s.index = s.index >= 0 ? s.index + 1 : 0;
            s.version += 1;
            s.cursor = h.id;
            takenOver(0);
            startAt(0);
          }
          return playerState();
        }
        case 'seek': {
          const t = current();
          s.posBase = Math.max(0, Math.min(Number(body.position) || 0, t ? t.duration - 1 : 0));
          s.posAt = now();
          changed();
          return playerState();
        }
        case 'jump': {  // from where it is now: as server/player.py jumped, shared/cases/jump.json
          const t = current(), by = body.seconds, at = position();
          if (!t || s.stopped || s.asleep?.[s.selected]) throw new Conflict('nothing is playing that can be moved');
          if (typeof by !== 'number' || !(Math.abs(by) <= 600)) throw new Error('seconds');
          s.posBase = by < 0 ? Math.max(0, at + by) : Math.max(at, Math.min(at + by, t.duration - 1));
          s.posAt = now();
          changed();
          return playerState();
        }
        case 'volume': {
          const max = s.maxVolume[s.selected] ?? 100;
          s.volume = Math.max(0, Math.min(max, Math.round(Number(body.volume) || 0)));
          changed();
          return playerState();
        }
        case 'queue/add': {
          const ids = body.playlist !== undefined ? playlistToPlay(body.playlist).ids : body.album_id !== undefined ? albumTrackIds(Number(body.album_id)) : (body.track_ids || []).map(Number);
          const add = entries(ids), missing = missingOf(ids, body);
          if (s.original && (body.where !== 'next' || !s.queue.length)) s.original.push(...add.map(q => q.entry));
          if (!s.queue.length) {
            s.queue = add;
            s.index = 0;
            s.version += 1;
            startAt(0);
            return { ...playerState(), ...missing };
          }
          const at = body.where === 'next' ? s.index + 1 : s.queue.length;
          if (body.where === 'next') besideCurrent(add, true);
          s.queue.splice(at, 0, ...add);
          return { ...edited(), ...missing };
        }
        case 'queue/remove': {
          const pos = placeOf(body);
          if (!(pos >= 0 && pos < s.queue.length)) throw new Conflict('no such queue entry');
          if (pos === s.index) throw new Conflict('this track is playing; skip it instead');
          s.queue.splice(pos, 1);
          if (pos < s.index) s.index -= 1;
          return edited();
        }
        case 'queue/move': {
          const n = s.queue.length, pos = placeOf(body);
          let to = Number(body.to);
          if (body.entry) {  // as many places up or down, never past the one that plays
            if (pos === s.index) throw new Conflict('this track is playing');
            const [first, last] = pos > s.index ? [s.index + 1, n - 1] : [0, s.index - 1];
            to = Math.max(first, Math.min(last, pos + to - Number(body.pos)));
          }
          if (!(pos >= 0 && pos < n && to >= 0 && to < n)) throw new Conflict('no such queue entry');
          if (jamNow() && pos > s.index) {  // a song of the house, among the house's own (server/player.py _own_step)
            const own = s.queue.flatMap((e, i) => (i > s.index && !e.guest ? [i] : [])), k = own.indexOf(pos);
            if (k < 0) throw new Conflict('a guest added this song: its turn decides the place');
            const passed = to === pos ? 0 : Math.max(1, own.filter(i => i >= Math.min(pos, to) && i <= Math.max(pos, to)).length - 1);
            to = own[Math.max(0, Math.min(own.length - 1, k + (to > pos ? passed : -passed)))];
          }
          const cur = s.queue[s.index]?.entry;
          s.queue.splice(to, 0, s.queue.splice(pos, 1)[0]);
          s.index = s.queue.findIndex(e => e.entry === cur);
          return edited();
        }
        case 'queue/jump': {
          let pos = placeOf(body);
          if (!(pos >= 0 && pos < s.queue.length)) throw new Conflict('no such queue entry');
          if (jamNow() && pos > s.index) {  // the guests' songs in between wait behind it (server/player.py _past_guests)
            const between = s.queue.slice(s.index + 1, pos), wait = between.filter(e => e.guest);
            s.queue.splice(s.index + 1, pos - s.index, ...between.filter(e => !e.guest), s.queue[pos], ...wait);
            pos -= wait.length;
          }
          takenOver(pos);
          startAt(pos);
          return edited();
        }
        case 'queue/clear':
          s.queue.splice(s.index + 1);
          return edited();
        default:
          throw new Error(`unknown command ${cmd}`);
      }
    }

    function resumePoint(t, by) {
      if (!t) return 0;
      const last = allHistory(by).reverse().find(h => h.track === t.id);
      return last && last.outcome === 'stopped' && last.position >= 10 && last.position < t.duration - 10 ? last.position : 0;
    }

    function historyRow(h) {
      const t = trackById.get(h.track), a = albumNow(t.album_id);
      return { id: h.id, title: t.title, artist: t.artist, album: a.title, duration: t.duration, started_at: h.started_at, ended_at: h.ended_at,
        position: h.position, listened: h.listened, outcome: h.outcome, renderer: h.on || 'Living Room', track_id: t.id, album_id: a.id, art_hash: a.art_hash };
    }

    function historyPage(before, limit) {
      tick();
      const rows = allHistory().reverse().filter(h => !before || h.id < before);
      const open = s.listen && !s.listen.quiet && chosen(s.listen.by) === who && !before && s.playing ? [{ id: BASE.length + s.nextListen, track: s.listen.track, started_at: s.listen.started_at,
        ended_at: Math.floor(now()), position: Math.floor(position()), listened: Math.floor(position() - s.listen.from), outcome: 'playing' }] : [];
      const items = open.concat(rows).slice(0, limit).map(historyRow);
      return { items, next_before: items.length === limit ? items[items.length - 1].id : null };
    }

    // shuffled: what comes in beside the current track, before it or `after` it, is there too when the order comes back
    function besideCurrent(added, after) {
      if (!s.original) return;
      const at = s.original.indexOf(s.queue[s.index]?.entry);
      s.original.splice(at < 0 ? 0 : at + (after ? 1 : 0), 0, ...added.map(q => q.entry));
    }

    function playHistory(id, resume) {
      tick();
      const h = allHistory().find(x => x.id === id);
      if (!h || !trackById.has(h.track)) throw new Conflict('this track is no longer in the library');
      const at = s.index >= 0 && s.index < s.queue.length ? s.index + 1 : 0;
      const next = { entry: s.nextEntry++, track: h.track, by: who };
      besideCurrent([next], true);
      s.queue.splice(at, 0, next);
      s.version += 1;
      const t = trackById.get(h.track);
      takenOver(at);
      startAt(at, resume && h.outcome === 'stopped' && h.position >= 10 && h.position < t.duration - 10 ? h.position : 0);
      return playerState();
    }

    function listenedByTrack() {
      const m = new Map();
      for (const h of allHistory()) m.set(h.track, (m.get(h.track) || 0) + h.listened);
      return m;
    }

    // ── library views ─────────────────────────────────────
    function albumJson(a) {
      const ids = albumTrackIds(a.id);
      return { ...a, liked: mine().likedAlbums.includes(a.id), tags: s.tags[a.id] || [], discs: a.discs || new Set((tracksOf.get(a.id) || []).map(t => t.disc_no || 0)).size, set: !!a.set, plays: ids.reduce((n, id) => n + (mine().plays[id] || 0), 0), arriving: false };
    }

    function trackJson(t) {
      return { ...t, liked: mine().likedTracks.includes(t.id), plays: mine().plays[t.id] || 0 };
    }

    function setDetail(st) {
      const heard = listenedByTrack();
      const discs = setDiscs(st);
      const tracks = discs.flatMap(d => tracksOf.get(d.album.id).map(t => ({ ...trackJson(t), ...discOf(t), disc_title: st.order ? st.title : d.name, listened: heard.get(t.id) || 0 })));
      if (st.order) tracks.sort((a, b) => a.track_no - b.track_no);
      const folders = discs.map(d => `/volume1/music/${d.album.folder}`);
      return { ...albumJson(setAlbum(st)), path: folders[0], paths: folders, set_id: st.sid, missing_discs: [], set_hint: null, info: null, labels: labelsOf(st.id), discogs_url: '', discogs_covers: false,
        merged: !!st.order, disc_art: st.order ? {} : Object.fromEntries(discs.map(d => [d.from, d.album.art_hash])), tracks, listened: tracks.reduce((n, t) => n + t.listened, 0) };
    }

    function albumDetail(id) {
      const st = setById(id) || setOf(id);
      if (st) return setDetail(st);
      const a = albumById.get(id);
      if (!a) return null;
      const d = D.albumDetail(id);
      const heard = listenedByTrack();
      const tracks = d.tracks.map(t => ({ ...trackJson({ ...t, artist: trackById.get(t.id).artist, title: trackById.get(t.id).title }), listened: heard.get(t.id) || 0 }));
      return { ...d, ...albumJson(a), tracks, listened: tracks.reduce((n, t) => n + t.listened, 0), labels: labelsOf(id), set_hint: setHint(id),
        titles_edited: tracks.filter(t => s.titles[t.id]).length };
    }

    /** Invented per album: the levelling of a device brings it to -14 LUFS. */
    function loudnessOf(id) { return -14 - (((id * 37) % 9) - 4.5); }

    /** What only the list of the albums says: the discs of a set keep their own. */
    function loudnessIn(a) {
      if (setById(a.id)?.order) return { loudness: loudnessOf(a.id) };
      return a.set ? { disc_loudness: setDiscs(setById(a.id)).map(d => [d.from, loudnessOf(d.album.id)]) } : { loudness: loudnessOf(a.id) };
    }

    function trackRows() {
      return TRACKS.map(t => {
        const a = albumNow(t.album_id);
        return {
          ...trackJson(t), ...discOf(t), album_id: a.id, album: a.title, art_hash: a.art_hash, year: a.year, genre: a.genre, added: a.added_at,
          last_played: mine().lastPlayed[t.id] || (mine().plays[t.id] ? D.NOW - 3600 : null),
        };
      });
    }

    /** The tracks of every album, for a client to keep (server/database.py catalog): what is empty is left out. */
    function catalog() {
      const albums = new Map();
      const pathOf = (id, track, codec) => `${albumNow(id).folder}/${track}.${codec === 'pcm_s16be' ? 'aiff' : codec}`;
      for (const { album_id: id, album, id: track, title, artist, track_no, disc_no, disc_title, duration, codec, sample_rate, bits, year, added } of trackRows()) {
        const t = { id: track, title, artist, track_no, disc_no, disc_title: disc_title === album ? '' : disc_title, duration, codec, sample_rate, bits, year, added, path: pathOf(id, track, codec), size: 1000 + track, version: `v${track}` };
        if (!albums.has(id)) albums.set(id, []);
        albums.get(id).push(Object.fromEntries(Object.entries(t).filter(([k, v]) => v || k === 'title')));
      }
      const order = (x, y) => (x.disc_no || 0) - (y.disc_no || 0) || (x.track_no || 0) - (y.track_no || 0);
      return { library: 'demo', albums: [...albums].sort((x, y) => x[0] - y[0]).map(([id, tracks]) => ({ id, key: `${albumNow(id).folder}\x1f${albumNow(id).title}`, tracks: tracks.sort(order) })) };
    }

    const SORTS = {
      title: r => r.title.toLowerCase(), artist: r => r.artist.toLowerCase(), album: r => r.album.toLowerCase(), year: r => r.year,
      duration: r => r.duration, added: r => r.added, plays: r => r.plays, played: r => r.last_played || 0, quality: r => r.sample_rate * r.bits,
    };

    function matches(r, q) {
      const hay = `${r.title} ${r.artist} ${r.album}`.toLowerCase();
      return q.toLowerCase().split(/\s+/).filter(Boolean).every(w => hay.includes(w));
    }

    function listTracks(p) {
      const key = SORTS[p.get('sort')] ? p.get('sort') : p.has('sort') ? 'artist' : 'added';  // as server/handler.py: no sort, the newest first
      const desc = (p.get('desc') ?? (p.has('sort') ? '0' : '1')) === '1';
      const q = p.get('q') || '';
      let rows = trackRows().filter(r => !q || matches(r, q));
      const f = SORTS[key];
      rows.sort((x, y) => {
        const a = f(x), b = f(y);
        return (typeof a === 'number' ? a - b : String(a).localeCompare(String(b))) * (desc ? -1 : 1) || x.id - y.id;
      });
      const offset = Number(p.get('offset') || 0), limit = Math.min(500, Number(p.get('limit') || 200));
      return { total: rows.length, offset, tracks: rows.slice(offset, offset + limit) };
    }

    // names that differ by their capital letters only are one (server/database.py one_case, one_spelling, userdata.py _as_written)
    const oneCase = name => String(name || '').trim().toLowerCase();
    const oneSpelling = counts => {
      const out = new Map();
      for (const [name, n] of counts) {
        const same = out.get(oneCase(name)) || { name, n, total: 0 };
        if (n > same.n) Object.assign(same, { name, n });
        same.total += n;
        out.set(oneCase(name), same);
      }
      return new Map([...out.values()].map(e => [e.name, e.total]));
    };
    const asWritten = (id, tag) => Object.entries(s.tags).flatMap(([other, list]) => (Number(other) === id ? [] : list)).find(t => oneCase(t) === oneCase(tag)) || tag;

    function tags() {
      const counts = {};
      for (const a of listed()) for (const t of s.tags[a.id] || []) counts[t] = (counts[t] || 0) + 1;
      return Object.entries(counts).map(([tag, count]) => ({ tag, count })).sort((x, y) => y.count - x.count || x.tag.localeCompare(y.tag));
    }

    /** The labels of an album; of a set, those of its discs. As server/labels.py, whose names that differ a little are one: here none do. */
    const labelId = name => name.toLowerCase().replace(/ (records|recordings)$/, '');
    function labelsOf(id) {
      const st = inUse().find(x => x.id === id);
      const names = (st ? setDiscs(st).map(d => d.album.id) : [id]).flatMap(n => (D.LABELS || {})[n] || []);
      return [...new Set(names)].map(name => ({ id: labelId(name), name }));
    }
    const TABS = ['albums', 'playlists', 'podcasts', 'radio', 'artists', 'genres', 'labels', 'tags', 'folders', 'tracks'];
    /** The tabs and the tags as this profile has them: what came since is in its place. */
    function order() {
      const own = { tabs: [], tags: [], ...mine().order }, tabs = own.tabs.filter(t => TABS.includes(t)), all = tags().map(t => t.tag);
      TABS.forEach((t, i) => { if (!tabs.includes(t)) tabs.splice(i ? tabs.indexOf(TABS[i - 1]) + 1 : 0, 0, t); });
      return { tabs, tags: [...new Set([...own.tags.filter(t => all.includes(t)), ...all])], changed: ['tabs', 'tags'].filter(w => own[w].length) };
    }

    /** Those that are not hidden, and those that are, by name (server-kotlin/shared/hidden_labels.md). */
    const labels = () => allLabels().filter(l => !s.labelsAway?.[l.id]);
    const hiddenLabels = () => Object.entries(s.labelsAway || {}).map(([id, name]) => ({ id, name, count: 0, albums: [], ...allLabels().find(l => l.id === id) })).sort((x, y) => x.name.localeCompare(y.name));
    function allLabels() {
      const found = {};
      for (const a of listed()) for (const l of labelsOf(a.id)) (found[l.id] ||= { ...l, count: 0, albums: [] }).albums.push(a.id);
      return Object.values(found).map(l => ({ ...l, count: l.albums.length, albums: l.albums.sort((x, y) => x - y) })).sort((x, y) => y.count - x.count || (x.id < y.id ? -1 : 1));
    }

    function stats(days) {
      const since = days ? now() - days * 86400 : 0;
      const plays = allHistory().filter(h => h.counted && h.ended_at >= since).map(h => [h.track, h.ended_at]);
      const by = (key) => {
        const m = new Map();
        for (const p of plays) {
          const t = trackById.get(p[0]);
          if (!t) continue;
          const k = key(t);
          const e = m.get(k) || { n: 0, last: 0, t, ids: new Set() };
          e.n += 1;
          e.last = Math.max(e.last, p[1]);
          e.ids.add(t.id);
          m.set(k, e);
        }
        return [...m.values()].sort((x, y) => y.n - x.n || y.last - x.last).slice(0, 20);
      };
      const album = t => albumNow(t.album_id);
      const tracks = plays.map(p => trackById.get(p[0])).filter(Boolean);
      return {
        days: days || null,
        totals: {
          plays: tracks.length, seconds: tracks.reduce((n, t) => n + t.duration, 0), tracks: new Set(tracks.map(t => t.id)).size,
          albums: new Set(tracks.map(t => album(t).id)).size, artists: new Set(tracks.map(t => oneCase(t.artist))).size, first: plays.length ? plays[0][1] : null,
        },
        top_albums: by(t => album(t).id).map(e => ({ album: album(e.t).title, plays: e.n, id: album(e.t).id, artist: album(e.t).artist, art_hash: album(e.t).art_hash })),
        top_tracks: by(t => t.id).map(e => ({ title: e.t.title, artist: e.t.artist, album: album(e.t).title, plays: e.n, id: e.t.id, album_id: album(e.t).id, art_hash: album(e.t).art_hash })),
        top_artists: by(t => oneCase(t.artist)).map(e => ({ artist: e.t.artist, plays: e.n, tracks: e.ids.size })),
        recent: allHistory().filter(h => h.counted).slice(-20).reverse().map(({ track: id, ended_at: at }) => {
          const t = trackById.get(id);
          return t && { title: t.title, artist: t.artist, album: album(t).title, played_at: at, id: t.id, album_id: album(t).id, art_hash: album(t).art_hash };
        }).filter(Boolean),
      };
    }

    // the listening history in detail, as server/listenstats.py computes it (keep both in step)
    const AGES = ['Same year', '1 to 4 years', '5 to 19 years', '20 to 49 years', '50 years or more'];
    /** What time it is there at `ts`, to be read with getUTC*; `tz` (minutes) when the zone has no name, or one we do not know. */
    function clockOf(zone, tz) {
      let there;
      try {
        there = zone && new Intl.DateTimeFormat('en-US', { timeZone: zone, hourCycle: 'h23', year: 'numeric', month: 'numeric', day: 'numeric', hour: 'numeric', minute: 'numeric' });
      } catch (e) { /* no such zone */ }
      const shifts = new Map();  // the same for a whole quarter of an hour
      return ts => {
        const quarter = Math.floor(ts / 900) * 900;
        if (!shifts.has(quarter)) {
          const p = there && Object.fromEntries(there.formatToParts(quarter * 1000).map(x => [x.type, Number(x.value)]));
          shifts.set(quarter, p ? Date.UTC(p.year, p.month - 1, p.day, p.hour, p.minute) / 1000 - quarter : tz * 60);
        }
        return new Date((ts + shifts.get(quarter)) * 1000);
      };
    }

    function listeningStats(days, tz, zone) {
      const since = days ? now() - days * 86400 : 0;
      const rows = allHistory().filter(h => h.started_at >= since && trackById.has(h.track)).sort((x, y) => x.started_at - y.started_at || x.id - y.id);
      const local = clockOf(zone, tz);
      const iso = d => d.toISOString().slice(0, 10);
      const add = (m, k, v) => m.set(k, (m.get(k) || 0) + v);
      const ranked = (m, n = 12) => [...m].filter(e => e[1] > 0).sort((x, y) => y[1] - x[1]).slice(0, n).map(([label, v]) => ({ label, seconds: Math.round(v) }));
      const perDay = new Map(), heat = Array.from({ length: 7 }, () => Array(24).fill(0));
      const genres = new Map(), decades = new Map(), formats = new Map(), quality = new Map(), ages = new Map();
      const tracks = new Set(), albums = new Set(), artists = new Set(), sessions = [];
      let seconds = 0, plays = 0;
      for (const r of rows) {
        const t = trackById.get(r.track), a = albumNow(t.album_id);
        const heard = Math.max(0, r.listened || 0);
        seconds += heard;
        plays += r.counted ? 1 : 0;
        const w = local(r.started_at);
        const d = perDay.get(iso(w)) || [0, 0];
        d[0] += heard; d[1] += 1;
        perDay.set(iso(w), d);
        heat[(w.getUTCDay() + 6) % 7][w.getUTCHours()] += heard;
        const g = (a.genre || '').split(/[,;/]/)[0].trim();
        add(genres, g ? g[0].toUpperCase() + g.slice(1) : 'Unknown', heard);
        add(decades, a.year ? `${Math.floor(a.year / 10) * 10}s` : 'Unknown', heard);
        const fmt = { flac: 'FLAC', mp3: 'MP3', wav: 'WAV', aif: 'AIFF', aiff: 'AIFF', aac: 'AAC' }[t.codec] || (t.codec || '?').toUpperCase();
        add(formats, fmt, heard);
        add(quality, fmt === 'MP3' || fmt === 'AAC' ? 'Lossy' : !t.sample_rate ? 'Unknown' : t.bits > 16 || t.sample_rate > 48000 ? 'Hi-res' : 'CD quality', heard);
        if (a.year) {
          const age = w.getUTCFullYear() - a.year;
          add(ages, AGES[age <= 0 ? 0 : age < 5 ? 1 : age < 20 ? 2 : age < 50 ? 3 : 4], heard);
        }
        tracks.add(t.id); albums.add(a.id); artists.add(oneCase(a.artist || t.artist));
        const ended = r.started_at + (r.position || 0);
        const ss = sessions[sessions.length - 1];
        if (ss && r.started_at - ss.end <= 1800) {
          ss.end = Math.max(ss.end, r.ended_at); ss.seconds += heard; ss.listens += 1;
        } else sessions.push({ start: r.started_at, end: Math.max(ended, r.ended_at), seconds: heard, listens: 1 });
      }
      const active = [...perDay.keys()].sort();
      let longest = 0, run = 0, longestEnd = null, prev = null;
      for (const day of active) {
        const dd = Date.parse(day);
        run = prev !== null && dd - prev === 86400000 ? run + 1 : 1;
        if (run > longest) { longest = run; longestEnd = day; }
        prev = dd;
      }
      const today = Date.parse(iso(local(now())));
      const current = prev !== null && today - prev <= 86400000 ? run : 0;
      let busiest = null;
      for (const [day, [sec, n]] of perDay) if (!busiest || sec > busiest.seconds) busiest = { day, seconds: Math.round(sec), listens: n };
      const ls = sessions.reduce((b, x) => (!b || x.end - x.start > b.end - b.start ? x : b), null);
      const closed = rows.filter(r => r.outcome !== 'playing');
      const outcomes = { finished: 0, skipped: 0, stopped: 0 };
      for (const r of closed) outcomes[r.outcome] += 1;
      const withDur = closed.filter(r => trackById.get(r.track).duration > 0);
      const skipped = new Map();
      for (const r of closed) {
        const t = trackById.get(r.track), a = albumNow(t.album_id);
        const e = skipped.get(t.id) || { title: t.title, artist: t.artist, album: a.title, skips: 0, listens: 0, id: t.id, album_id: a.id, art_hash: a.art_hash };
        e.listens += 1;
        e.skips += r.outcome === 'skipped' ? 1 : 0;
        skipped.set(t.id, e);
      }
      // albums played start to finish: every track finished, one after the other
      const full = new Map();
      let runAlbum = null, runTracks = new Set(), runOk = true;
      const closeRun = () => {
        const need = runAlbum ? tracksOf.get(runAlbum).length : 0;
        if (runAlbum && runOk && need >= 3 && runTracks.size >= need) full.set(runAlbum, (full.get(runAlbum) || 0) + 1);
      };
      for (const r of closed) {
        const t = trackById.get(r.track);
        if (t.album_id !== runAlbum || runTracks.has(t.id)) {
          closeRun();
          runAlbum = t.album_id; runTracks = new Set(); runOk = true;
        }
        runTracks.add(t.id);
        runOk = runOk && r.outcome === 'finished';
      }
      closeRun();
      return {
        days: days || null, tz: Math.round((local(now()) / 1000 - now()) / 60),
        totals: { seconds: Math.round(seconds), listens: rows.length, plays, tracks: tracks.size, albums: albums.size, artists: artists.size,
          first: rows.length ? rows[0].started_at : null, days_active: perDay.size },
        per_day: active.map(day => ({ day, seconds: Math.round(perDay.get(day)[0]), listens: perDay.get(day)[1] })),
        busiest_day: busiest,
        streak: { current, longest, longest_end: longestEnd },
        longest_session: ls && { start: Math.round(ls.start), end: Math.round(ls.end), seconds: Math.round(ls.seconds), listens: ls.listens },
        sessions: sessions.length,
        heatmap: heat.map(row => row.map(Math.round)),
        genres: ranked(oneSpelling(genres)),
        decades: ranked(decades, 99).sort((x, y) => (x.label === 'Unknown') - (y.label === 'Unknown') || x.label.localeCompare(y.label)),
        formats: ranked(formats, 99),
        quality: ranked(quality, 99),
        ages: AGES.filter(k => ages.get(k)).map(label => ({ label, seconds: Math.round(ages.get(label)) })),
        library: { albums: albums.size, albums_total: listed().length, tracks: tracks.size, tracks_total: TRACKS.length },
        outcomes,
        skip_rate: closed.length ? outcomes.skipped / closed.length : null,
        completion: withDur.length ? withDur.reduce((n, r) => n + Math.min(1, (r.listened || 0) / trackById.get(r.track).duration), 0) / withDur.length : null,
        most_skipped: [...skipped.values()].filter(e => e.skips >= 2)
          .sort((x, y) => y.skips - x.skips || y.skips / y.listens - x.skips / x.listens || x.title.localeCompare(y.title)).slice(0, 10),
        full_albums: [...full.values()].reduce((n, v) => n + v, 0),
        top_full_albums: [...full].sort((x, y) => y[1] - x[1]).slice(0, 10).map(([id, times]) => {
          const a = albumNow(id);  // a whole disc of a set counts, as on the server
          return { album: a.title, artist: a.artist, id: a.id, art_hash: a.art_hash, times };
        }),
      };
    }

    /** The last scan, and how often new music is looked for (Settings > Library; server/scanner.py check_minutes). */
    function scanState() {
      return { ...D.LIBRARIES.scan, check_min: s.scanCheck ?? 5 };
    }

    const look = () => {
      const theme = mine().theme || s.theme;
      return { theme, meters: mine().meterLook || s.meterLook || 'dark', cover_colors: mine().coverColors || s.coverColors || (theme === 'wax' ? 'off' : 'slight') };
    };

    // ── lyrics (only the Kotlin server has them): off until they are turned on, and then most of the tracks have some ──
    const lyricsOf = id => (!s.lyricsOn || isEpisode(id) || id % 4 === 0 ? '' : id % 7 === 0 ? 'plain' : 'synced');
    const lyricsState = () => (s.lyricsOn ? { on: true, synced: TRACKS.filter(t => lyricsOf(t.id) === 'synced').length, plain: TRACKS.filter(t => lyricsOf(t.id) === 'plain').length, tracks: TRACKS.length } : { on: false });

    // ── a jam (server/jam.py): two friends who are not there come in, and add a song each now and then ──
    const JAM = { lasts: 6 * 3600, code: 15 * 60, quiet: 30 * 60, again: 5 * 60 };
    const FRIENDS = [{ after: 6, name: 'Lea', color: 'straw' }, { after: 14, name: 'Tom', color: 'sky' }];
    const letter = name => (name.match(/[\p{L}\p{N}]/u)?.[0] || '?').toUpperCase();

    /** The jam that runs, with what the friends did meanwhile. */
    function jamNow() {
      const j = s.jam;
      if (!j) return null;
      const since = now() - j.began;
      if (s.playing) j.heard = now();
      if (since >= JAM.lasts || now() - j.heard >= JAM.quiet) { endJam(); return null; }
      FRIENDS.forEach((f, i) => {
        if (since >= f.after && !j.came.includes(i) && j.began + f.after < j.code_ends) {
          j.came.push(i);
          j.guests.push({ number: i + 1, name: f.name, letter: letter(f.name), color: f.color, added: 0, at: f.after });
        }
      });
      for (const g of j.guests) {
        const songs = Math.min(3, Math.floor((since - g.at) / 8));  // one each 8 seconds, three in all
        while (g.added < songs) {
          const t = TRACKS[(g.number * 37 + g.added * 53) % TRACKS.length];
          s.queue.push({ entry: s.nextEntry++, track: t.id, by: j.by, guest: g.number, uncounted: true });
          g.added += 1;
          inTurns();
          if (s.ended && !s.sleep && now() - j.heard < JAM.again) startAt(nextIndex() ?? s.index);  // the queue came to its end by itself a moment ago
        }
      }
      return s.jam;
    }

    /** Everybody's songs one after the other, whoever is at home as one of them (server/turns.py). */
    function inTurns() {
      const waits = s.queue.splice(s.index + 1), last = s.queue[s.index]?.guest || 0, order = [...new Set([0, ...s.jam.guests.map(g => g.number), last, ...waits.map(e => e.guest || 0)])];
      let at = order.indexOf(last);
      while (waits.length) {
        do at = (at + 1) % order.length; while (!waits.some(e => (e.guest || 0) === order[at]));
        s.queue.push(...waits.splice(waits.findIndex(e => (e.guest || 0) === order[at]), 1));
      }
      s.version += 1;
    }

    /** What waits is the house's from now on, and still counts for nobody (server/player.py end_turns). */
    function endJam() {
      for (const e of s.queue) delete e.guest;
      Object.assign(s, s.jam.modes, { jam: null });
      s.version += 1;
    }

    function jamState() {
      const j = jamNow(), mark = j?.host ?? profiles().find(p => p.id === who)?.name;
      if (!j) return { running: false, name: mark };
      const left = Math.max(0, Math.round(j.code_ends - now())), device = D.RENDERERS.renderers.find(r => r.udn === s.selected);
      return {
        running: true, name: j.host, letter: letter(j.host), by: j.by, address: left ? `https://music.example.com/jam#${j.code}` : '', code_seconds: left,
        seconds: Math.round(JAM.lasts - (now() - j.began)), may_skip: j.may_skip, player: { udn: s.selected, name: device?.name || '' },
        guests: j.guests.map(({ at, ...g }) => ({ ...g, waiting: s.queue.slice(s.index + 1).filter(e => e.guest === g.number).length })),
      };
    }

    function jamPost(what, body) {
      const no = (status, why, error) => err(status, error, { why });
      if (!s.jamOn) return no(404, 'off', 'A jam is not turned on here.');
      const j = jamNow(), code = () => ({ code: Array.from({ length: 43 }, () => 'abcdefghijkmnpqrstuvwxyz23456789'[Math.floor(Math.random() * 32)]).join(''), code_ends: now() + JAM.code });
      if (what === 'start') {
        if (j) return no(409, 'runs', 'A jam is on already.');
        if (!s.selected || s.selected.startsWith('browser:')) return no(409, 'browser', 'Choose a player at home first: a jam is not for the music in a browser.');
        if (mine().incognito) return no(409, 'private', 'Incognito is on: turn it off first.');
        s.jam = { modes: { repeat: s.repeat || 'off', shuffle: !!s.shuffle }, heard: now(), host: body.name || profiles().find(p => p.id === who)?.name || 'Home', by: who, began: now(), may_skip: false, guests: [], came: [], ...code() };
        Object.assign(s, { repeat: 'off', shuffle: false, original: null });  // the turns decide
        return ok(jamState());
      }
      if (!j) return no(409, 'none', 'There is no jam now.');
      if (what === 'name') {
        const name = String(body.name || '').trim();
        if (!name || name.length > 20) return no(400, 'name', 'A name has 1 to 20 letters.');
        j.host = name;
      } else if (what === 'code') Object.assign(j, code());
      else if (what === 'close') j.code_ends = 0;
      else if (what === 'skip') j.may_skip = !!body.on;
      else if (what === 'away') {
        if (!j.guests.some(g => g.number === body.guest)) return no(404, 'guest', 'This guest is not in the jam.');
        j.guests = j.guests.filter(g => g.number !== body.guest);
        j.code_ends = 0;
        s.queue = s.queue.filter((e, i) => i <= s.index || e.guest !== body.guest);
        inTurns();
      } else if (what === 'end') endJam();
      else return no(400, 'asked', 'This cannot be asked of a jam.');
      return ok(jamState());
    }

    function status() {
      tick();
      return {
        albums: listed().length, tracks: TRACKS.length, music_dir: '/music', scan: scanState(), regrouped: s.regrouped,
        album_info: { running: false }, covers: { running: false }, labels: { running: false, done: 0, total: 0 }, box_sets: { running: false }, version: 'demo', library: 'demo',
        profiles: profiles(), profile: who, admin: admin(), podcasts: !!s.podcastsOn, ...(s.radioOn ? { radio: true } : {}), jam: jamNow() ? 'runs' : s.jamOn ? 'can' : '', ...look(),
      };
    }

    // ── routing ───────────────────────────────────────────
    const ok = body => ({ status: 200, body });
    const err = (status, error, extra = {}) => ({ status, body: { ...extra, error } });

    /** What a client tells later (server/outbox.py): each line once. The pretend history takes no listens, and `older` knows only of other lines, but for an episode's place. */
    const told = new Map();  // the line's id -> true; and when each like and tag was last changed
    function outbox(body) {
      const { lines, server, before } = body, now = clock() / 1000;
      if (!Array.isArray(lines) || typeof server !== 'string' || typeof body.now !== 'number') return { status: 400, body: { error: 'send server, now, before and lines' } };
      if (lines.length > 100) return { status: 413, body: { error: '100 lines at most' } };
      if (server !== 'demo') return { status: 409, body: { error: 'these lines are for another server' } };
      const again = !!before && !told.has(before), { albums } = catalog(), asks = who;
      const answer = lines.map(line => {
        const { id, what, at, profile, on } = line || {};
        if (typeof id !== 'string' || !/^[\w-]{16,64}$/.test(id)) return { id: String(id || ''), is: 'refused', why: 'line' };
        if (told.has(id)) return { id, is: 'known' };
        if (!['listen', 'like', 'tag', 'episode', 'bookmark'].includes(what)) return { id, is: 'refused', why: typeof what === 'string' ? 'unknown' : 'line' };
        if (!profiles().some(p => p.id === profile)) return { id, is: 'refused', why: 'profile' };
        if (what === 'bookmark' && line.gone === true) {  // always works, and one that comes later stays away
          if (!/^[A-Za-z0-9]{32}$/.test(line.mark)) return { id, is: 'refused', why: 'line' };
          told.set(id, true);
          const marks = marksOf(profile), i = marks.findIndex(m => m.id === line.mark);
          if (i >= 0 && !marks[i].episode) return { id, is: 'older' };
          marks.splice(i >= 0 ? i : marks.length, 1, { id: line.mark, episode: 0 });
          return { id, is: 'taken' };
        }
        if (['episode', 'bookmark'].includes(what) || (what === 'like' && line.kind === 'episode')) {
          if (!s.podcastsOn) return { id, is: 'refused', why: 'off' };
          const e = episodeOf.get(line.episode), theirs = podcastsOf(profile);
          if (what === 'bookmark') {
            const { mark, position, color, comment } = line, ofText = x => x == null || typeof x === 'string';
            if (!/^[A-Za-z0-9]{32}$/.test(mark) || !(at >= 0) || !(Number.isFinite(position) && position >= 0 && position <= 360000) || !ofText(color) || !ofText(comment)) return { id, is: 'refused', why: 'line' };
          } else if (what === 'like' ? !(at >= 0) || typeof on !== 'boolean' : ![at, line.position].every(x => Number.isFinite(x) && x >= 0) || typeof line.played !== 'boolean') return { id, is: 'refused', why: 'line' };
          if (!e || e.podcast !== line.podcast || !theirs.follows.includes(e.podcast) || (e.title !== line.title && (!line.published || e.published !== line.published))) return { id, is: 'refused', why: 'episode' };
          if (what === 'bookmark') {
            const marks = marksOf(profile), old = marks.find(m => m.id === line.mark), then = Math.min(at, now);
            if (!old && marks.filter(m => m.episode === e.id).length >= 200) return { id, is: 'refused', why: 'full' };
            told.set(id, true);
            if (old && !old.episode) return { id, is: 'older' };
            const m = old || { id: line.mark, episode: e.id, position: Math.round(line.position * 10) / 10, color: '', comment: '' };
            if (!old) marks.push(m);
            let news = !old;
            for (const [name, value] of [['color', line.color], ['comment', line.comment]]) {
              if (value == null || then <= (told.get(`${line.mark} ${name}`) || 0)) continue;
              told.set(`${line.mark} ${name}`, then);
              m[name] = name === 'color' ? (MARK_COLORS.includes(value) ? value : '') : [...value.trim()].slice(0, 200).join('');
              news = true;
            }
            return { id, is: news ? 'taken' : 'older' };
          }
          told.set(id, true);
          if (what === 'like') {
            const name = JSON.stringify(['like of an episode', profile, e.id]), likes = likedOf(profile);
            if (at <= (told.get(name) || 0)) return { id, is: 'older' };
            told.set(name, at);
            if (on) likes[e.id] ??= Math.min(at, now);
            else delete likes[e.id];
            return { id, is: 'taken' };
          }
          const then = Math.min(at, now), over = line.played || episodeOver(line.position, e.duration);
          if (then <= (theirs.places[e.id]?.changed || 0)) return { id, is: 'older' };
          theirs.places[e.id] = { position: over ? 0 : Math.min(Math.round(line.position * 10) / 10, 360000), played: over, changed: then };
          return { id, is: 'taken' };
        }
        told.set(id, true);
        if (what === 'listen') return { id, is: 'taken' };
        const name = JSON.stringify([what, what === 'like' ? profile : String(line.tag).toLowerCase(), line.key || line.album]);
        if (at <= (told.get(name) || 0)) return { id, is: 'older' };
        told.set(name, at);
        const album = albums.find(a => a.key === (line.key || line.album));
        if (what === 'tag' && album) {
          const rest = (s.tags[album.id] || []).filter(t => t.toLowerCase() !== line.tag.toLowerCase());
          s.tags[album.id] = on ? [...rest, line.tag] : rest;
        } else if (what === 'like') {
          who = profile;
          const found = line.kind === 'album' ? album : albums.flatMap(a => a.tracks).find(t => t.path === line.key);
          const list = line.kind === 'album' ? mine().likedAlbums : mine().likedTracks, i = found ? list.indexOf(found.id) : -1;
          if (found && on && i < 0) list.push(found.id);
          if (found && !on && i >= 0) list.splice(i, 1);
        }
        return { id, is: 'taken' };
      });
      who = asks;
      changed();
      return ok({ now, again, lines: answer });
    }

    function handle(method, path, params, body = {}) {
      dirty = false;
      who = chosen(params.get('profile'));
      const res = route(method, path, params, body);
      return { ...res, changed: dirty };
    }

    function route(method, path, params, body) {
      let m;
      if (method === 'GET') {
        if (path === '/api/albums') return ok(listed().map(a => ({ ...albumJson(a), ...loudnessIn(a) })));
        if ((m = path.match(/^\/api\/albums\/(\d+)$/))) return albumDetail(Number(m[1])) ? ok(albumDetail(Number(m[1]))) : err(404, 'not found');
        if ((m = path.match(/^\/api\/albums\/(\d+)\/details$/))) return details(Number(m[1])) ? ok(details(Number(m[1]))) : err(404, 'not found');
        if ((m = path.match(/^\/api\/albums\/(\d+)\/covers$/))) return ok({ candidates: D.coverCandidates(params.get('source'), Number(m[1])) });
        if ((m = path.match(/^\/api\/tracks\/(\d+)\/waveform$/))) {
          const t = playable(Number(m[1]));
          return t ? ok(D.waveformJson(t.duration, t.id)) : err(404, 'not found');
        }
        if ((m = path.match(/^\/api\/tracks\/(\d+)\/lyrics$/))) {
          const t = playable(Number(m[1])), kind = t && lyricsOf(t.id);
          return kind ? ok(D.lyrics(t.duration, kind)) : err(404, 'not found');
        }
        if (path === '/api/settings/lyrics') return ok(lyricsState());
        if ((m = path.match(/^\/api\/tracks\/(\d+)\/meters$/))) {
          const t = playable(Number(m[1]));
          return t ? ok(D.metersJson(t.duration, t.id)) : err(404, 'not found');
        }
        if (path === '/api/hello') return ok({ app: 'wax-player', api: 1, version: 'demo', can: ['hidden_labels', 'order'], library: 'demo', server: 'demo' });
        if (path === '/api/status') return ok(status());
        if (path === '/api/settings/podcasts') return ok({ on: !!s.podcastsOn, off: '' });
        if (path === '/api/settings/radio') return ok({ on: !!s.radioOn, off: '' });
        if (path === '/api/radio') return s.radioOn ? ok({ stations: stations() }) : err(404, 'not found');
        if (path === '/api/settings/jam') return ok({ on: !!s.jamOn, off: '', built: true });
        if (path === '/api/jam') return s.jamOn ? ok(jamState()) : err(404, 'A jam is not turned on here.', { why: 'off' });
        if (path === '/api/settings/small_stream') return ok({ on: !!s.smallStream, off: '' });
        if (path === '/api/profiles') return ok(profilesAnswer());
        if (path === '/api/setup') return ok({ needed: false, folders: D.LIBRARIES.folders, metadata_online: true, metadata_online_locked: false, version: 'demo' });
        if (path === '/api/player') return ok(playerState());
        if (path === '/api/podcasts' || path.startsWith('/api/podcasts/')) return podcastsGet(path, params);
        if (path === '/api/player/queue') return ok(queueView());
        if (path === '/api/history') {
          const before = Number(params.get('before')) || null;
          return ok(historyPage(before, Math.max(1, Math.min(200, Number(params.get('limit')) || 50))));
        }
        if (path === '/api/history/usage') {
          const all = allHistory();
          return ok({ listens: all.length, bytes: all.length * ROW_BYTES, first: all.length ? all[0].started_at : null, limit_mb: s.historyLimit, limits_mb: LIMITS_MB });
        }
        if (path === '/api/renderers') return ok(renderers());
        if (path === '/api/playing') {
          const devices = renderers().renderers.map(r => ({ udn: r.udn, name: r.name, playing: r.playing, ours: r.playing }));
          devices.sort((a, b) => (b.udn === s.selected) - (a.udn === s.selected));
          return ok({ queue_auto: s.queueMode === 'auto', known: true, devices });
        }
        if (path === '/api/tags') return ok(tags());
        if (path === '/api/labels') return ok(labels());
        if (path === '/api/labels/hidden') return ok(hiddenLabels());
        if (path === '/api/order') return ok(order());
        if (path === '/api/catalog') return ok(catalog());
        if (path === '/api/playlists') return ok(playlistsAnswer(params.get('deleted') === '1', /^\d{1,12}$/.test(params.get('track') || '') ? Number(params.get('track')) : null));
        if ((m = path.match(/^\/api\/playlists\/([\w-]+)$/))) return playlistHere(m[1]) ? ok(playlistPage(playlistHere(m[1]))) : err(404, 'not found');
        if (path === '/api/liked/tracks') {
          return ok(mine().likedTracks.map(id => trackById.get(id)).filter(Boolean).map(t => {
            const a = albumNow(t.album_id);
            return { ...trackJson(t), album_id: a.id, album: a.title, art_hash: a.art_hash };
          }));
        }
        if (path === '/api/stats') return ok(stats(Number(params.get('days')) || 0));
        if (path === '/api/stats/listening') {
          const tz = Number(params.get('tz')) || 0;
          return ok(listeningStats(Number(params.get('days')) || 0, Math.abs(tz) <= 840 ? tz : 0, params.get('zone')));
        }
        if (path === '/api/stats/library') return ok(D.LIBRARY_STATS);
        if (path === '/api/library/duplicates') return ok(duplicates());
        if (path === '/api/sets/suggestions') return ok(suggestions());
        if (path === '/api/sets/draft') {
          const d = draft((params.get('albums') || '').split(',').filter(Boolean).map(Number), params.get('alone') === '1');
          return !d ? err(404, 'not found') : d.error ? err(400, d.error) : ok(d);
        }
        if (path === '/api/library/trash') return ok(trashStatus());
        // server/moved.py: one album whose folder was renamed a day ago
        if (path === '/api/library/moved') {
          return ok({ albums: ALBUMS.slice(0, 1).map(a => ({
            album_id: a.id, title: a.title, artist: a.artist, from_folder: `New/${a.title}`, to_folder: `${a.artist}/${a.title}`, moved_at: D.NOW - 86400,
          })) });
        }
        // server/updates.py: the demo is no release, and asks GitHub nothing
        if (path === '/api/update') return ok(updateState());
        if (path === '/api/update/notes') return ok({ releases: D.releaseNotes || [] });
        if (path === '/api/discogs') return ok({ configured: false, username: '', error: '', online: true, search: { running: false, done: 0, total: 0, found: 0 }, local: true });
        if (path === '/api/outside') return err(404, 'not found');  // the demo has no port for outside
        if (path === '/api/log') return err(404, 'not found');  // there is no server that says anything
        if (path === '/api/backup') return ok(backupState());
        if (path === '/api/libraries') return ok({ ...D.LIBRARIES, scan: scanState() });
        if (path === '/api/fs') return ok({ path: '/music', parent: '/', folders: ['Fake Music', 'Vinyl Rips'] });
        if (path === '/api/tracks') return ok(listTracks(params));
        if (path === '/api/search') {
          const q = params.get('q') || '';
          const spoken = name => name.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase().trim().replace(/^the\s+/, '');
          const own = r => spoken(r.artist) === spoken(q);  // the artist's own tracks before those that mention the name
          const words = spoken(q).split(/\s+/), has = text => words.every(w => spoken(text).split(/\s+/).some(t => t.startsWith(w)));
          const is = text => spoken(text) === spoken(q);  // shared/cases/search.json, as server/database.py has it
          const kind = r => (is(r.album) ? 0 : is(r.title) ? 1 : has(r.album) ? 3 : has(r.title) ? 2 : 4), together = r => kind(r) % 3 === 0;
          const order = (a, b) => own(b) - own(a) || kind(a) - kind(b) || (together(a) ? a.album.length - b.album.length || a.album_id - b.album_id || a.disc_no - b.disc_no || a.track_no - b.track_no : 0);
          return ok({ query: q, tracks: q ? trackRows().filter(r => matches(r, q) && (!params.get('tag') || (s.tags[r.album_id] || []).includes(params.get('tag'))) && (params.get('liked') !== '1' || r.liked)).sort(order).slice(0, 50) : [] });
        }
        return err(404, 'not found');
      }
      if (method !== 'POST') return err(405, 'method not allowed');
      if (!ANYONE.test(path) && !admin().may) return err(403, 'Only an admin can change this.', { admin: true });
      if (path.startsWith('/api/admin/')) return adminPost(path, body);
      if ((m = path.match(/^\/api\/albums\/(\d+)\/tags$/))) {
        const id = Number(m[1]);
        if (!albumById.has(id) && !setById(id)) return err(404, 'not found');
        const clean = [];
        for (const t of body.tags || []) {
          const tag = String(t).trim().replace(/\s+/g, ' ').slice(0, 40);
          if (tag && !clean.some(c => c.toLowerCase() === tag.toLowerCase())) clean.push(tag);
        }
        s.tags[id] = clean.slice(0, 30).map(t => ((s.tags[id] || []).includes(t) ? t : asWritten(id, t)));
        s.tagged = (s.tagged || 0) + 1;
        changed();
        return ok(albumDetail(id));
      }
      if ((m = path.match(/^\/api\/albums\/(\d+)\/details$/))) return saveDetails(Number(m[1]), body);
      if ((m = path.match(/^\/api\/albums\/(\d+)\/titles(\/find)?$/))) {
        if (!albumDetail(Number(m[1]))) return err(404, 'not found');
        return m[2] ? ok({ editions: editionsOf(Number(m[1])) }) : saveTitles(Number(m[1]), body);
      }
      if (/^\/api\/albums\/\d+\/cover\/upload$/.test(path)) return err(400, 'The demo does not keep pictures');
      if ((m = path.match(/^\/api\/albums\/(\d+)\/(cover|cover\/reset|info\/refresh)$/))) {
        const id = Number(m[1]);
        return albumDetail(id) ? ok(albumDetail(id)) : err(404, 'not found');
      }
      if (path === '/api/sets' || path.startsWith('/api/sets/')) return setsPost(path, body);
      if (path === '/api/profiles' || path.startsWith('/api/profiles/')) return profilesPost(path, body);
      if (path === '/api/outbox') return outbox(body);
      if (path.startsWith('/api/podcasts/')) return podcastsPost(path, body);
      if (path === '/api/playlists' || path.startsWith('/api/playlists/')) return playlistsPost(path, body);
      if (path === '/api/like') {
        const id = Number(body.id);
        if (body.kind === 'episode') {
          if (!s.podcastsOn) return podcastsOff();
          const likes = likedOf(), e = episodeOf.get(id);
          if (body.liked && (!e || !podcastsOf().follows.includes(e.podcast))) return err(404, 'not found');
          if (!body.liked) delete likes[id];
          else likes[id] ??= now();
          changed();
          return ok({ kind: 'episode', id, liked: !!body.liked });
        }
        const list = body.kind === 'album' ? mine().likedAlbums : body.kind === 'track' ? mine().likedTracks : null;
        if (!list) return err(400, 'kind must be album, track or episode');
        const i = list.indexOf(id);
        if (body.liked && i < 0) list.push(id);
        if (!body.liked && i >= 0) list.splice(i, 1);
        changed();
        return ok({ kind: body.kind, id, liked: !!body.liked });
      }
      if ((m = path.match(/^\/api\/history\/(\d+)\/play$/))) {
        try {
          const answer = playHistory(Number(m[1]), !!body.resume);
          if (!s.asleep[s.selected]) return ok(answer);
          s.asleep = { ...s.asleep, [s.selected]: false };  // it wakes up
          return ok(playerState());
        } catch (e) {
          return err(409, e.message, playerState());
        }
      }
      if (path === '/api/history/limit') {
        const mb = Number(body.mb);
        if (!LIMITS_MB.includes(mb)) return err(400, `limit must be one of ${LIMITS_MB}`);
        s.historyLimit = mb;
        prune();
        changed();
        const all = allHistory();
        return ok({ listens: all.length, bytes: all.length * ROW_BYTES, first: all.length ? all[0].started_at : null, limit_mb: mb, limits_mb: LIMITS_MB });
      }
      if (path === '/api/scan') return { status: 202, body: { ok: true, scan: D.LIBRARIES.scan } };
      if (path.startsWith('/api/library/')) return removalPost(path, body || {});
      if (path.startsWith('/api/discogs/')) return err(409, 'The demo does not use a Discogs token');
      if (path === '/api/update' || path.startsWith('/api/update/')) return err(409, 'The demo is not installed anywhere: it does not update');
      if (path.startsWith('/api/backup/')) return backupPost(path, body || {});
      if (path === '/api/setup/finish') return ok({ needed: false });
      if (path === '/api/libraries/add' || path === '/api/libraries/remove') return err(400, 'The demo has no music folders to change');
      if (path === '/api/renderers/search') return { status: 202, body: renderers() };
      // playing in this browser needs the music files: the demo has none (server/browser.py on a real server)
      if (path === '/api/browser/select') return err(400, 'The demo has no music files: on your own Wax Player, this plays in the browser');
      if (path === '/api/browser/sync') return ok({ active: false });
      if (path === '/api/browser/bye') return ok({ ok: true });
      if (path === '/api/renderers/select') {
        if (!D.RENDERERS.renderers.some(r => r.udn === body.udn)) return err(400, 'unknown device');
        choose(body.udn);
        if (s.playing && s.asleep[s.selected]) s.asleep = { ...s.asleep, [s.selected]: false };  // the music came along: it wakes up
        s.volume = Math.min(s.volume, s.maxVolume[s.selected] ?? 100);
        changed();
        return ok(playerState());
      }
      if (path === '/api/settings/radio') {
        if (typeof body.on !== 'boolean') return err(400, 'on: true or false');
        s.radioOn = body.on;
        if (!body.on) s.station = null;
        return ok({ on: s.radioOn, off: '' });
      }
      if (path.startsWith('/api/radio/')) return radioPost(path, body);
      if (path === '/api/settings/podcasts') {
        if (typeof body.on !== 'boolean') return err(400, 'on: true or false');
        s.podcastsOn = body.on;
        if (!body.on) noEpisodes();
        changed();
        return ok({ on: s.podcastsOn, off: '' });
      }
      if (path === '/api/settings/jam') {
        if (typeof body.on !== 'boolean') return err(400, 'on: true or false');
        s.jamOn = body.on;
        if (!s.jamOn && s.jam) endJam();
        return ok({ on: s.jamOn, off: '', built: true });
      }
      if (path === '/api/order') {  // at most 200 names, each once (server-kotlin/shared/order.md)
        for (const [what, known] of [['tabs', TABS], ['tags', null]]) {
          const list = body[what];
          if (list === undefined) continue;
          if (!Array.isArray(list) || list.length > 200 || new Set(list).size !== list.length || list.some(n => typeof n !== 'string' || !n || (known && !known.includes(n)))) return err(400, `${what}: a list of names, each once`);
        }
        for (const what of ['tabs', 'tags']) if (body[what]) (mine().order ||= {})[what] = body[what];
        return ok(order());
      }
      if (path === '/api/labels/hidden') {
        if (typeof body.id !== 'string' || typeof body.hidden !== 'boolean') return err(400, 'id: a label of /api/labels, hidden: true or false');
        const l = allLabels().find(x => x.id === body.id), away = { ...s.labelsAway };
        if (body.hidden ? !l : !away[body.id]) return err(404, 'not found');
        if (body.hidden) away[l.id] = l.name; else delete away[body.id];
        s.labelsAway = away;
        s.labelsTurn = (s.labelsTurn || 0) + 1;
        return ok(hiddenLabels());
      }
      if (path === '/api/settings/lyrics') {
        if (typeof body.on !== 'boolean') return err(400, 'on: true or false');
        s.lyricsOn = body.on;
        changed();
        return ok(lyricsState());
      }
      if (path.startsWith('/api/jam/')) return jamPost(path.replace('/api/jam/', ''), body);
      if (path === '/api/settings/small_stream') {
        if (typeof body.on !== 'boolean') return err(400, 'on: true or false');
        s.smallStream = body.on;
        changed();
        return ok({ on: s.smallStream, off: '' });
      }
      if (path === '/api/settings/scan_check') {
        if (![0, 1, 5, 15, 60].includes(body.minutes)) return err(400, 'minutes must be one of 0, 1, 5, 15, 60');
        s.scanCheck = body.minutes;
        changed();
        return ok({ scan: scanState() });
      }
      if (path === '/api/settings/theme') {  // server/appearance.py choose: the theme, the look of its meters, or both
        const THEMES = ['black-hifi', 'blue-glow', 'graphite', 'pixel', 'silver-hifi', 'wax'];
        if ('meters' in body && !['dark', 'light'].includes(body.meters)) return err(400, 'meters must be one of dark, light');
        if ('cover_colors' in body && !['off', 'slight', 'more'].includes(body.cover_colors)) return err(400, 'cover_colors must be one of more, off, slight');
        if (('theme' in body || !('meters' in body || 'cover_colors' in body)) && !THEMES.includes(body.theme)) return err(400, `theme must be one of ${THEMES.join(', ')}`);
        if ('meters' in body) mine().meterLook = body.meters;
        if ('cover_colors' in body) mine().coverColors = body.cover_colors;
        if ('theme' in body) mine().theme = body.theme;
        changed();
        return ok(look());
      }
      if (path === '/api/settings/queue_mode') {
        if (!['auto', 'device', 'shared'].includes(body.mode)) return err(400, 'queue mode must be one of auto, device, shared');
        s.queueMode = body.mode;
        changed();
        return ok({ queue_mode: s.queueMode === 'shared' ? 'shared' : 'device', queue_auto: s.queueMode === 'auto' });
      }
      if (path === '/api/renderers/power') {
        if (!D.RENDERERS.renderers.some(r => r.udn === body.udn)) return err(409, 'renderer not found, search again');
        tick();
        if (body.on) s.asleep = { ...(s.asleep || {}), [body.udn]: false };
        else fallAsleep(body.udn);
        changed();
        return ok(renderers());
      }
      if (path === '/api/renderers/idle_sleep') {
        if (![0, 10, 20, 30, 60, 120].includes(body.minutes)) return err(400, 'minutes must be one of 0, 10, 20, 30, 60, 120');
        s.idleSleep = { ...(s.idleSleep || {}), [body.udn]: body.minutes };
        changed();
        return ok(renderers());
      }
      if (path === '/api/renderers/volume_again') return ok(renderers());  // every pretend device has a volume
      if (path === '/api/renderers/levelling') {
        s.levelling = { ...(s.levelling || {}), [body.udn]: !!body.on };
        changed();
        return ok(renderers());
      }
      if (path.startsWith('/api/devicetest')) {
        return err(409, 'The demo has no sound: the device test needs a real device');
      }
      if (path.startsWith('/api/calibration')) {
        return err(409, 'The demo has no sound: the timing calibration needs a real device');
      }
      if (path === '/api/renderers/meters') {
        const m = { ...meterSettings(body.udn) };
        if ('delay_ms' in body) {
          const v = Math.round(Number(body.delay_ms));
          if (!(v >= -2000 && v <= 2000)) return err(400, 'delay must be between -2000 and 2000 ms');
          m.delay_ms = v;
        }
        if ('power_w' in body) {
          const v = Math.round(Number(body.power_w));
          if (!(v >= 1 && v <= 5000)) return err(400, 'power must be between 1 and 5000 W');
          m.power_w = v;
        }
        if ('sensitivity' in body) {
          const v = Math.round(Number(body.sensitivity));
          if (!(v >= 50 && v <= 130)) return err(400, 'sensitivity must be between 50 and 130 %');
          m.sensitivity = v;
        }
        s.meters = { ...(s.meters || {}), [body.udn]: { delay_ms: m.delay_ms, power_w: m.power_w, sensitivity: m.sensitivity } };
        changed();
        return ok(renderers());
      }
      if (path === '/api/renderers/max_volume') {
        const v = Math.round(Number(body.max_volume));
        if (!(v >= 1 && v <= 100)) return err(400, 'max volume must be between 1 and 100');
        s.maxVolume[body.udn] = v;
        if (body.udn === s.selected) s.volume = Math.min(s.volume, v);
        changed();
        return ok(renderers());
      }
      if (path.startsWith('/api/player/')) {
        const no = body.playlist !== undefined && playlistToPlay(body.playlist, path === '/api/player/play' ? body.item : null);
        if (no.error) return no.status === 404 ? err(404, no.error) : err(no.status, no.error, playerState());
        try {
          return ok(command(path.slice('/api/player/'.length), body));
        } catch (e) {
          if (e instanceof Conflict) return err(409, e.message, playerState());
          if (e instanceof Gone) return err(404, e.message);
          return err(400, `bad request: ${e.message}`);
        }
      }
      return err(404, 'not found');
    }

    return { handle, state: () => JSON.parse(JSON.stringify(s)), reset: () => { s = initial(); layEdits(); } };
  }

  const api = { createFakeApi };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.WaxFakeApi = api;
})(typeof self !== 'undefined' ? self : this);
