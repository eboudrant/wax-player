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
      listen: null,  // the open listen: { track, started_at }
      cursor: null,  // Back past the start of the queue: the history listen played last
      historyLimit: 0,
      nextListen: 1,  // ids of the visit's listens, after the dataset's
      prunedBefore: 0,  // listens up to this id were removed by the size limit
      selected: D.RENDERERS.selected,
      maxVolume: Object.fromEntries(D.RENDERERS.renderers.map(r => [r.udn, r.max_volume])),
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

    // ── the simulated device ──────────────────────────────
    const now = () => clock() / 1000;
    const current = () => (s.index >= 0 && s.index < s.queue.length ? trackById.get(s.queue[s.index].track) : null);
    const position = () => (s.playing ? s.posBase + (now() - s.posAt) : s.posBase);

    function allHistory() {
      const visit = s.history.map((h, i) => listen(h, BASE.length + i + 1));  // rows already carry their id
      return BASE.concat(visit).filter(h => h.id > s.prunedBefore);
    }

    /** Close the open listen: finished at the end of the track, else `outcome` (skipped, stopped). */
    function closeListen(outcome, at = position()) {
      const l = s.listen;
      s.listen = null;
      if (!l) return;
      const t = trackById.get(l.track);
      if (!t) return;
      const end = Math.min(at, t.duration);
      if (end >= t.duration - 5) outcome = 'finished';
      const heard = Math.max(0, end - l.from);
      if (outcome === 'skipped' && heard < 5) return;  // only passed through (Back, Next pressed quickly): not a listen
      const row = { id: BASE.length + s.nextListen++, track: t.id, started_at: l.started_at, ended_at: Math.floor(now()),
        position: Math.round(end), listened: Math.round(heard), outcome, counted: counts(t, heard) };
      s.history.push(row);
      if (s.history.length > 3000) s.history.splice(0, s.history.length - 3000);
      if (row.counted) {
        s.plays[t.id] = (s.plays[t.id] || 0) + 1;
        s.lastPlayed[t.id] = now();
      }
      prune();
    }

    function prune() {
      if (!s.historyLimit) return;
      const all = allHistory();
      const keep = Math.floor(s.historyLimit * 1e6 / ROW_BYTES);
      if (all.length > keep) s.prunedBefore = all[all.length - keep - 1].id;
    }

    function startAt(index, pos = 0) {
      if (s.listen) closeListen('skipped');
      s.index = index;
      s.posBase = pos;
      s.posAt = now();
      s.playing = true;
      s.stopped = false;
      const t = current();
      s.listen = t ? { track: t.id, started_at: Math.floor(now()), from: pos } : null;
      changed();
    }

    /** Move the clock on: finished tracks are counted and the next one starts (gapless, as on the real device). */
    function tick() {
      let t = current();
      while (s.playing && t && position() >= t.duration) {
        const over = position() - t.duration;
        closeListen('finished', t.duration);
        if (s.index + 1 < s.queue.length) {
          s.index += 1;
          s.posBase = over;
          s.posAt = now();
          s.listen = { track: current().id, started_at: Math.floor(now() - over), from: 0 };
        } else {
          s.playing = false;
          s.stopped = true;
          s.posBase = 0;
        }
        changed();
        t = current();
      }
    }

    function renderers() {
      return {
        renderers: D.RENDERERS.renderers.map(r => ({ ...r, selected: r.udn === s.selected, last_seen: now(), max_volume: s.maxVolume[r.udn] ?? 100 })),
        selected: s.selected, searching: false, last_search: now(), filter: '', listener_error: '',
      };
    }

    function playerState() {
      tick();
      const dev = renderers().renderers.find(r => r.selected) || null;
      const t = s.stopped ? null : current();
      const a = t && albumById.get(t.album_id);
      return {
        renderer: dev,
        transport: !t ? 'STOPPED' : s.playing ? 'PLAYING' : 'PAUSED_PLAYBACK',
        playing: !!t && s.playing,
        external: false,
        now: null,
        track: t && { id: t.id, title: t.title, artist: t.artist, album: a.title, album_id: a.id, art_hash: a.art_hash, duration: t.duration, liked: s.likedTracks.includes(t.id) },
        position: t ? Math.floor(position()) : 0,
        index: s.index,
        queue_length: s.queue.length,
        queue_version: s.version,
        has_next: s.index + 1 < s.queue.length,
        has_previous: s.index > 0 || allHistory().length > 0,
        volume: s.volume,
        can_volume: !!dev,
        max_volume: dev ? dev.max_volume : 100,
        connected: !!dev,
        error: '',
      };
    }

    function queueView() {
      tick();
      return {
        index: s.index, version: s.version,
        items: s.queue.map((e, pos) => {
          const t = trackById.get(e.track);
          const a = albumById.get(t.album_id);
          return { pos, entry: e.entry, id: t.id, title: t.title, artist: t.artist, duration: t.duration, album_id: a.id, album: a.title, art_hash: a.art_hash, current: pos === s.index };
        }),
      };
    }

    const entries = ids => ids.filter(id => trackById.has(id)).map(id => ({ entry: s.nextEntry++, track: id }));
    const albumTrackIds = id => (tracksOf.get(id) || []).map(t => t.id);

    function edited() {
      s.version += 1;
      changed();
      return playerState();
    }

    class Conflict extends Error {}

    function command(cmd, body) {
      tick();
      if (!s.selected && cmd !== 'volume') throw new Conflict('Choose a device first');
      switch (cmd) {
        case 'play': {
          const ids = body.album_id !== undefined ? albumTrackIds(Number(body.album_id)) : (body.track_ids || []).map(Number);
          s.queue = entries(ids);
          s.cursor = null;
          let index = Number(body.index || 0);
          if (body.track_id !== undefined) index = Math.max(0, ids.indexOf(Number(body.track_id)));
          s.version += 1;
          startAt(Math.min(index, s.queue.length - 1));
          return playerState();
        }
        case 'pause':
          s.posBase = position();
          s.playing = false;
          changed();
          return playerState();
        case 'resume':
          if (s.stopped) startAt(Math.max(0, s.index), resumePoint(current()));
          else { s.posAt = now(); s.playing = true; changed(); }
          return playerState();
        case 'stop':
          closeListen('stopped');
          s.playing = false;
          s.stopped = true;
          s.posBase = 0;
          changed();
          return playerState();
        case 'next':
          if (s.index + 1 >= s.queue.length) throw new Conflict('end of the queue');
          startAt(s.index + 1);
          return playerState();
        case 'previous': {
          if (position() > 3 && current()) startAt(s.index, 0);
          else if (s.index > 0) startAt(s.index - 1);
          else {
            // the start of the queue: on into the history, one listen further back on each press
            const cur = current()?.id;
            const h = allHistory().reverse().find(x => (s.cursor === null || x.id < s.cursor) && x.track !== cur);
            if (!h) {
              if (current()) startAt(s.index, 0);
              return playerState();
            }
            s.queue.unshift({ entry: s.nextEntry++, track: h.track });
            s.index = s.index >= 0 ? s.index + 1 : 0;
            s.version += 1;
            s.cursor = h.id;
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
        case 'volume': {
          const max = s.maxVolume[s.selected] ?? 100;
          s.volume = Math.max(0, Math.min(max, Math.round(Number(body.volume) || 0)));
          changed();
          return playerState();
        }
        case 'queue/add': {
          const ids = body.album_id !== undefined ? albumTrackIds(Number(body.album_id)) : (body.track_ids || []).map(Number);
          const add = entries(ids);
          if (!s.queue.length) {
            s.queue = add;
            s.index = 0;
            s.version += 1;
            startAt(0);
            return playerState();
          }
          const at = body.where === 'next' ? s.index + 1 : s.queue.length;
          s.queue.splice(at, 0, ...add);
          return edited();
        }
        case 'queue/remove': {
          const pos = Number(body.pos);
          if (!(pos >= 0 && pos < s.queue.length)) throw new Conflict('no such queue entry');
          if (pos === s.index) throw new Conflict('this track is playing; skip it instead');
          s.queue.splice(pos, 1);
          if (pos < s.index) s.index -= 1;
          return edited();
        }
        case 'queue/move': {
          const pos = Number(body.pos), to = Number(body.to), n = s.queue.length;
          if (!(pos >= 0 && pos < n && to >= 0 && to < n)) throw new Conflict('no such queue entry');
          const cur = s.queue[s.index]?.entry;
          s.queue.splice(to, 0, s.queue.splice(pos, 1)[0]);
          s.index = s.queue.findIndex(e => e.entry === cur);
          return edited();
        }
        case 'queue/jump': {
          const pos = Number(body.pos);
          if (!(pos >= 0 && pos < s.queue.length)) throw new Conflict('no such queue entry');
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

    function resumePoint(t) {
      if (!t) return 0;
      const last = allHistory().reverse().find(h => h.track === t.id);
      return last && last.outcome === 'stopped' && last.position >= 10 && last.position < t.duration - 10 ? last.position : 0;
    }

    function historyRow(h) {
      const t = trackById.get(h.track), a = albumById.get(t.album_id);
      return { id: h.id, title: t.title, artist: t.artist, album: a.title, duration: t.duration, started_at: h.started_at, ended_at: h.ended_at,
        position: h.position, listened: h.listened, outcome: h.outcome, renderer: 'Living Room', track_id: t.id, album_id: a.id, art_hash: a.art_hash };
    }

    function historyPage(before, limit) {
      tick();
      const rows = allHistory().reverse().filter(h => !before || h.id < before);
      const open = s.listen && !before && s.playing ? [{ id: BASE.length + s.nextListen, track: s.listen.track, started_at: s.listen.started_at,
        ended_at: Math.floor(now()), position: Math.floor(position()), listened: Math.floor(position() - s.listen.from), outcome: 'playing' }] : [];
      const items = open.concat(rows).slice(0, limit).map(historyRow);
      return { items, next_before: items.length === limit ? items[items.length - 1].id : null };
    }

    function playHistory(id, resume) {
      tick();
      const h = allHistory().find(x => x.id === id);
      if (!h || !trackById.has(h.track)) throw new Conflict('this track is no longer in the library');
      const at = s.index >= 0 && s.index < s.queue.length ? s.index + 1 : 0;
      s.queue.splice(at, 0, { entry: s.nextEntry++, track: h.track });
      s.version += 1;
      const t = trackById.get(h.track);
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
      return { ...a, liked: s.likedAlbums.includes(a.id), tags: s.tags[a.id] || [], plays: ids.reduce((n, id) => n + (s.plays[id] || 0), 0) };
    }

    function trackJson(t) {
      return { ...t, liked: s.likedTracks.includes(t.id), plays: s.plays[t.id] || 0 };
    }

    function albumDetail(id) {
      const a = albumById.get(id);
      if (!a) return null;
      const d = D.albumDetail(id);
      const heard = listenedByTrack();
      const tracks = d.tracks.map(t => ({ ...trackJson(t), listened: heard.get(t.id) || 0 }));
      return { ...d, ...albumJson(a), tracks, listened: tracks.reduce((n, t) => n + t.listened, 0) };
    }

    function trackRows() {
      return TRACKS.map(t => {
        const a = albumById.get(t.album_id);
        return {
          ...trackJson(t), album: a.title, art_hash: a.art_hash, year: a.year, genre: a.genre, added: a.added_at,
          last_played: s.lastPlayed[t.id] || (s.plays[t.id] ? D.NOW - 3600 : null),
        };
      });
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
      const key = SORTS[p.get('sort')] ? p.get('sort') : 'artist';
      const desc = p.get('desc') === '1';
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

    function tags() {
      const counts = {};
      for (const a of ALBUMS) for (const t of s.tags[a.id] || []) counts[t] = (counts[t] || 0) + 1;
      return Object.entries(counts).map(([tag, count]) => ({ tag, count })).sort((x, y) => y.count - x.count || x.tag.localeCompare(y.tag));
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
      const album = t => albumById.get(t.album_id);
      const tracks = plays.map(p => trackById.get(p[0])).filter(Boolean);
      return {
        days: days || null,
        totals: {
          plays: tracks.length, seconds: tracks.reduce((n, t) => n + t.duration, 0), tracks: new Set(tracks.map(t => t.id)).size,
          albums: new Set(tracks.map(t => t.album_id)).size, artists: new Set(tracks.map(t => t.artist)).size, first: plays.length ? plays[0][1] : null,
        },
        top_albums: by(t => t.album_id).map(e => ({ album: album(e.t).title, plays: e.n, id: e.t.album_id, artist: album(e.t).artist, art_hash: album(e.t).art_hash })),
        top_tracks: by(t => t.id).map(e => ({ title: e.t.title, artist: e.t.artist, album: album(e.t).title, plays: e.n, id: e.t.id, album_id: e.t.album_id, art_hash: album(e.t).art_hash })),
        top_artists: by(t => t.artist).map(e => ({ artist: e.t.artist, plays: e.n, tracks: e.ids.size })),
        recent: allHistory().filter(h => h.counted).slice(-20).reverse().map(({ track: id, ended_at: at }) => {
          const t = trackById.get(id);
          return t && { title: t.title, artist: t.artist, album: album(t).title, played_at: at, id: t.id, album_id: t.album_id, art_hash: album(t).art_hash };
        }).filter(Boolean),
      };
    }

    function status() {
      tick();
      return {
        albums: ALBUMS.length, tracks: TRACKS.length, music_dir: '/music', scan: D.LIBRARIES.scan, regrouped: 0,
        album_info: { running: false }, covers: { running: false }, box_sets: { running: false }, version: 'demo',
      };
    }

    // ── routing ───────────────────────────────────────────
    const ok = body => ({ status: 200, body });
    const err = (status, error, extra = {}) => ({ status, body: { error, ...extra } });

    function handle(method, path, params, body = {}) {
      dirty = false;
      const res = route(method, path, params, body);
      return { ...res, changed: dirty };
    }

    function route(method, path, params, body) {
      let m;
      if (method === 'GET') {
        if (path === '/api/albums') return ok(ALBUMS.map(albumJson));
        if ((m = path.match(/^\/api\/albums\/(\d+)$/))) return albumDetail(Number(m[1])) ? ok(albumDetail(Number(m[1]))) : err(404, 'not found');
        if ((m = path.match(/^\/api\/albums\/(\d+)\/covers$/))) return ok({ candidates: D.coverCandidates(params.get('source'), Number(m[1])) });
        if ((m = path.match(/^\/api\/tracks\/(\d+)\/waveform$/))) {
          const t = trackById.get(Number(m[1]));
          return t ? ok(D.waveformJson(t.duration, t.id)) : err(404, 'not found');
        }
        if (path === '/api/status') return ok(status());
        if (path === '/api/setup') return ok({ needed: false, folders: D.LIBRARIES.folders, metadata_online: true, metadata_online_locked: false, version: 'demo' });
        if (path === '/api/player') return ok(playerState());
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
        if (path === '/api/tags') return ok(tags());
        if (path === '/api/liked/tracks') {
          return ok(s.likedTracks.map(id => trackById.get(id)).filter(Boolean).map(t => {
            const a = albumById.get(t.album_id);
            return { ...trackJson(t), album: a.title, art_hash: a.art_hash };
          }));
        }
        if (path === '/api/stats') return ok(stats(Number(params.get('days')) || 0));
        if (path === '/api/stats/library') return ok(D.LIBRARY_STATS);
        if (path === '/api/libraries') return ok(D.LIBRARIES);
        if (path === '/api/fs') return ok({ path: '/music', parent: '/', folders: ['Fake Music', 'Vinyl Rips'] });
        if (path === '/api/tracks') return ok(listTracks(params));
        if (path === '/api/search') {
          const q = params.get('q') || '';
          return ok({ query: q, tracks: q ? trackRows().filter(r => matches(r, q)).slice(0, 50) : [] });
        }
        return err(404, 'not found');
      }
      if (method !== 'POST') return err(405, 'method not allowed');
      if ((m = path.match(/^\/api\/albums\/(\d+)\/tags$/))) {
        const id = Number(m[1]);
        if (!albumById.has(id)) return err(404, 'not found');
        const clean = [];
        for (const t of body.tags || []) {
          const tag = String(t).trim().replace(/\s+/g, ' ').slice(0, 40);
          if (tag && !clean.some(c => c.toLowerCase() === tag.toLowerCase())) clean.push(tag);
        }
        s.tags[id] = clean.slice(0, 30);
        changed();
        return ok(albumDetail(id));
      }
      if ((m = path.match(/^\/api\/albums\/(\d+)\/(cover|cover\/reset|info\/refresh)$/))) {
        const id = Number(m[1]);
        return albumById.has(id) ? ok(albumDetail(id)) : err(404, 'not found');
      }
      if (path === '/api/like') {
        const id = Number(body.id), list = body.kind === 'album' ? s.likedAlbums : body.kind === 'track' ? s.likedTracks : null;
        if (!list) return err(400, 'kind must be album or track');
        const i = list.indexOf(id);
        if (body.liked && i < 0) list.push(id);
        if (!body.liked && i >= 0) list.splice(i, 1);
        changed();
        return ok({ kind: body.kind, id, liked: !!body.liked });
      }
      if ((m = path.match(/^\/api\/history\/(\d+)\/play$/))) {
        try {
          return ok(playHistory(Number(m[1]), !!body.resume));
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
      if (path === '/api/setup/finish') return ok({ needed: false });
      if (path === '/api/libraries/add' || path === '/api/libraries/remove') return err(400, 'The demo has no music folders to change');
      if (path === '/api/renderers/search') return { status: 202, body: renderers() };
      if (path === '/api/renderers/select') {
        if (!D.RENDERERS.renderers.some(r => r.udn === body.udn)) return err(400, 'unknown device');
        s.selected = body.udn;
        s.volume = Math.min(s.volume, s.maxVolume[s.selected] ?? 100);
        changed();
        return ok(playerState());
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
        try {
          return ok(command(path.slice('/api/player/'.length), body));
        } catch (e) {
          if (e instanceof Conflict) return err(409, e.message, playerState());
          return err(400, `bad request: ${e.message}`);
        }
      }
      return err(404, 'not found');
    }

    return { handle, state: () => JSON.parse(JSON.stringify(s)), reset: () => { s = initial(); } };
  }

  const api = { createFakeApi };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.WaxFakeApi = api;
})(typeof self !== 'undefined' ? self : this);
