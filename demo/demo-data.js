// The demo site's collection: demo/demo-albums.js turned into the same shape as the screenshot tests' fake data
// (demo/fake-data.js), so demo/fake-api.js serves either.
// The owner's part is invented and seeded, so every visitor starts from the same library: file formats, folders, date added,
// tags, likes and about two years of listening history.
// Loaded with require() in Node and importScripts() in the service worker (as self.WaxDemoData).

(function (root) {
  function createDemoData({ ALBUMS: CATALOG }, FAKE) {
    const NOW = Math.floor(Date.now() / 1000 / 86400) * 86400;  // today, so "recently added" and stats look current
    const DAY = 86400;

    // small deterministic random generator: the same library for every visitor
    let seed = 20261206;
    const rand = () => {
      seed = (seed * 1664525 + 1013904223) % 4294967296;
      return seed / 4294967296;
    };
    const pick = list => list[Math.floor(rand() * list.length)];

    const TAGS = ['desert island', 'sunday morning', 'late night', 'own on vinyl', 'road trip', 'dinner', 'headphones'];

    const FORMATS = [
      [0.52, 'FLAC 16/44.1', 'flac', 44100, 16], [0.12, 'FLAC 24/96', 'flac', 96000, 24], [0.06, 'FLAC 24/48', 'flac', 48000, 24],
      [0.04, 'FLAC 24/192', 'flac', 192000, 24], [0.18, 'MP3', 'mp3', 44100, 0], [0.05, 'AIFF 16/44.1', 'aiff', 44100, 16],
      [0.03, 'WAV 16/44.1', 'wav', 44100, 16],
    ];
    const format = () => {
      let r = rand();
      for (const f of FORMATS) if ((r -= f[0]) <= 0) return f;
      return FORMATS[0];
    };

    const ALBUMS = [], TRACKS = new Map(), META = new Map(), ARTIST_NAMES = [...new Set(CATALOG.map(c => c.artist))];
    CATALOG.forEach((c, i) => {
      const id = i + 1;
      const [, label, codec, rate, bits] = format();
      const year = Number((c.date || '').slice(0, 4)) || 0;
      const tracks = c.tracks.map(([title, duration, disc]) => ({ title, duration, disc }));
      const added = NOW - c.added * DAY;
      const tags = [];
      for (const t of TAGS) if (rand() < 0.07) tags.push(t);
      const album = {
        id, title: c.title, artist: c.artist, year, genre: c.genre, format: label,
        track_count: tracks.length, duration: tracks.reduce((s, t) => s + t.duration, 0), added_at: added,
        art_hash: `demo${id}`, cover_color: c.color,
        folder: `${c.genre}/${c.artist.replace(/\//g, '-')} - ${c.title.replace(/\//g, '-')}${year ? ` (${year})` : ''}`,
        tags, liked: rand() < 0.1, plays: 0,
      };
      ALBUMS.push(album);
      META.set(id, c);
      let disc = 0, no = 0;
      TRACKS.set(id, tracks.map((t, n) => {
        if (t.disc !== disc) { disc = t.disc; no = 0; }
        no += 1;
        return {
          id: id * 1000 + n + 1, title: t.title, artist: c.artist, track_no: no, disc_no: t.disc, disc_title: c.title,
          duration: t.duration, codec, sample_rate: rate, bits,
          path: `${album.folder}/${t.disc ? `${t.disc}-` : ''}${String(no).padStart(2, '0')}.${codec === 'aiff' ? 'aif' : codec}`,
          liked: rand() < 0.03, plays: 0,
        };
      }));
    });

    // listening history: sessions at the listener's usual hours (evenings, weekend mornings and afternoons), often a
    // whole album from the start, sometimes a shuffle of favourites with skips; more of them in the last months
    const favourites = ALBUMS.filter(() => rand() < 0.12);
    const HISTORY = [];
    const nowMs = Date.now();
    const HOURS = { weekday: [7, 8, 12, 18, 19, 20, 20, 21, 21, 21, 22, 22, 23], weekend: [9, 10, 10, 11, 14, 15, 16, 17, 20, 21, 21, 22] };
    for (let n = 0; HISTORY.length < 2600; n++) {
      const daysAgo = n < 8 ? n + 1 : 1 + Math.floor(Math.pow(rand(), 1.7) * 730);  // the last week every day: a streak
      const day = new Date(nowMs);
      day.setHours(0, 0, 0, 0);
      day.setDate(day.getDate() - daysAgo);
      const weekend = day.getDay() === 0 || day.getDay() === 6;
      let t = day.getTime() / 1000 + pick(weekend ? HOURS.weekend : HOURS.weekday) * 3600 + Math.floor(rand() * 3000);
      const albumRun = rand() < 0.6;
      const a = rand() < 0.6 ? pick(favourites) : pick(ALBUMS);
      const tracks = albumRun ? TRACKS.get(a.id).slice(0, rand() < 0.7 ? undefined : 2 + Math.floor(rand() * 4))
        : Array.from({ length: 5 + Math.floor(rand() * 8) }, () => pick(TRACKS.get((rand() < 0.7 ? pick(favourites) : pick(ALBUMS)).id)));
      for (const tr of tracks) {
        const r = rand();
        const [outcome, pos] = r < (albumRun ? 0.95 : 0.72) ? ['finished', tr.duration]
          : r < (albumRun ? 0.98 : 0.92) ? ['skipped', Math.round(tr.duration * (0.03 + rand() * 0.4))]
            : ['stopped', Math.round(tr.duration * (0.2 + rand() * 0.6))];
        HISTORY.push(outcome === 'finished' ? [tr.id, Math.round(t + pos), outcome] : [tr.id, Math.round(t + pos), outcome, pos]);
        t += pos + 2;
        if (outcome === 'stopped') break;
      }
    }
    HISTORY.sort((x, y) => x[1] - y[1]);
    for (const [id, , outcome, pos] of HISTORY) {
      const t = TRACKS.get(Math.floor(id / 1000)).find(x => x.id === id);
      const heard = outcome === 'finished' ? t.duration : pos;
      if (t.duration >= 30 && heard >= Math.min(t.duration / 2, 240)) t.plays += 1;  // a play, as the server counts it
    }
    for (const a of ALBUMS) a.plays = TRACKS.get(a.id).reduce((s, t) => s + t.plays, 0);
    const top = [...ALBUMS].sort((x, y) => y.plays - x.plays);

    const coverSvg = hash => META.get(Number(String(hash).replace(/^demo/, '')))?.cover || FAKE.coverSvg(String(hash));  // a podcast's picture is FAKE's

    function tracksFor(album) {
      return (TRACKS.get(album.id) || []).map(t => ({ ...t }));
    }

    function albumDetail(id) {
      const a = ALBUMS.find(x => x.id === id) || ALBUMS[0];
      const c = META.get(a.id);
      return {
        ...a, path: `/volume1/music/${a.folder}`, tracks: tracksFor(a), discogs_url: '', discogs_covers: false,  // the demo has no token
        info: { status: 'found', first_release_date: c.date, primary_type: 'Album', genres: c.tags, lead: c.about, source: c.source, links: c.links },
      };
    }

    function coverCandidates(source, albumId) {
      const a = ALBUMS.find(x => x.id === Number(albumId));
      return a && source === 'files' ? [{ source, label: 'folder.jpg', detail: '', digest: a.art_hash, thumb: `/art/${a.art_hash}-300.jpg` }] : [];
    }

    function waveformJson(duration, trackId = 0) {
      let s = trackId * 7919 + 17;
      const r = () => { s = (s * 1103515245 + 12345) % 2147483648; return s / 2147483648; };
      const a = 4 + r() * 10, b = r() * 6, intro = 0.04 + r() * 0.1, outro = 0.8 + r() * 0.15;
      const points = Array.from({ length: 1000 }, (_, i) => {
        const x = i / 1000;
        const env = x < intro ? 0.35 + (x / intro) * 0.45 : x > outro ? 0.8 - ((x - outro) / (1 - outro)) * 0.6 : 0.72 + 0.18 * Math.sin(x * a + b);
        return Math.max(0, Math.min(255, Math.round(255 * env * (0.78 + 0.22 * r()))));
      });
      return { duration, points };
    }

    // library statistics, as /api/stats/library computes them on a real server
    function libraryStats() {
      const all = ALBUMS.flatMap(a => TRACKS.get(a.id).map(t => ({ t, a })));
      const bytesPerSec = t => (t.codec === 'mp3' ? 40000 : (t.sample_rate * t.bits * 2) / 8 * (t.codec === 'flac' ? 0.6 : 1));
      const size = list => list.reduce((s, { t }) => s + t.duration * bytesPerSec(t), 0);
      const dur = list => list.reduce((s, { t }) => s + t.duration, 0);
      const group = (key, list = all) => {
        const m = new Map();
        for (const x of list) {
          const k = key(x);
          if (!m.has(k)) m.set(k, []);
          m.get(k).push(x);
        }
        return m;
      };
      const count = (m, f = v => v.length) => [...m].map(([label, v]) => ({ label, count: f(v) })).sort((x, y) => y.count - x.count);
      const albumsOnly = list => new Set(list.map(x => x.a.id)).size;
      const formats = [...group(({ t }) => t.codec.toUpperCase())].map(([label, v]) => ({ label, tracks: v.length, size: size(v), duration: dur(v) }));
      const quality = count(group(({ t }) => (t.codec === 'mp3' ? 'Lossy' : t.bits > 16 || t.sample_rate > 48000 ? 'Hi-res' : 'CD quality')));
      const resolutions = count(group(({ t }) => (t.bits ? `${t.bits} bit / ${t.sample_rate / 1000} kHz` : 'Lossy')))
        .filter(r => r.label !== 'Lossy');
      const decades = count(group(({ a }) => (a.year ? `${Math.floor(a.year / 10) * 10}s` : 'Unknown')), albumsOnly).sort((x, y) => x.label.localeCompare(y.label));
      const added = count(group(({ a }) => String(new Date(a.added_at * 1000).getUTCFullYear())), albumsOnly).sort((x, y) => x.label.localeCompare(y.label));
      const genres = count(group(({ a }) => a.genre), albumsOnly).slice(0, 12);
      const artists = count(group(({ a }) => a.artist), albumsOnly).slice(0, 10);
      const bySize = ALBUMS.map(a => ({ a, s: size(TRACKS.get(a.id).map(t => ({ t, a }))) })).sort((x, y) => y.s - x.s);
      const longest = [...ALBUMS].sort((x, y) => y.duration - x.duration)[0];
      const longTrack = all.reduce((m, x) => (x.t.duration > m.t.duration ? x : m), all[0]);
      const brief = a => ({ id: a.id, title: a.title, artist: a.artist, art_hash: a.art_hash });
      return {
        totals: { albums: ALBUMS.length, tracks: all.length, artists: new Set(ALBUMS.map(a => a.artist)).size, size: size(all), duration: dur(all), folders: 1 },
        formats, quality, resolutions, decades, added, genres, artists,
        folders: [{ display: '/volume1/music', tracks: all.length, size: size(all), available: true }],
        yours: {
          liked_albums: ALBUMS.filter(a => a.liked).length, liked_tracks: all.filter(x => x.t.liked).length,
          tagged_albums: ALBUMS.filter(a => a.tags.length).length, never_played: ALBUMS.filter(a => !a.plays).length,
          no_cover: 0, info_found: ALBUMS.length, info_pending: 0,
        },
        biggest_albums: bySize.slice(0, 3).map(({ a, s }) => ({ ...brief(a), size: s })),
        longest_album: { ...brief(longest), duration: longest.duration },
        longest_track: { title: longTrack.t.title, duration: longTrack.t.duration, album: { ...brief(longTrack.a), duration: longTrack.a.duration } },
      };
    }

    const total = ALBUMS.reduce((s, a) => s + a.track_count, 0);
    // the owner's playlists: a track of each of some albums, one thrown away (server/playlists.py)
    const nth = (list, n) => list.map((a, i) => TRACKS.get(a.id)[(n + i) % TRACKS.get(a.id).length].id);
    const PLAYLISTS = [
      { id: 'demo-playlist-0001', name: 'Demo mix', changed: NOW - 3600, tracks: nth(ALBUMS.slice(0, 15), 2) },
      { id: 'demo-playlist-0002', name: 'Sunday morning', changed: NOW - 7200, tracks: nth(top.slice(0, 14), 1) },
      { id: 'demo-playlist-0003', name: 'For the train', changed: NOW - 3 * 86400, tracks: nth(top.slice(6, 15), 0) },
      { id: 'demo-playlist-0004', name: 'Rain on the roof', changed: NOW - 9 * 86400, tracks: nth(top.slice(10, 18), 2) },
      { id: 'demo-playlist-0005', name: 'Old favourites', changed: NOW - 40 * 86400, deleted_at: NOW - 5 * 86400, tracks: nth(top.slice(2, 7), 0) },
    ];
    return {
      PODCASTS: FAKE.PODCASTS, PODCAST_PLACES: FAKE.PODCAST_PLACES, PODCAST_FOUND: FAKE.PODCAST_FOUND, PLAYLISTS, NOW, ALBUMS, SETS: [], tracksFor, albumDetail, coverCandidates, waveformJson, metersJson: FAKE.metersJson, coverSvg,
      HISTORY, START_ALBUMS: [ALBUMS[0].id, ALBUMS[1].id], theme: 'wax',
      RENDERERS: FAKE.RENDERERS,
      LIBRARIES: {
        folders: [{ name: '', path: '/music', display: '/volume1/music', primary: true, available: true, tracks: total }],
        scan: { ...FAKE.LIBRARIES.scan, started_at: NOW - 400, finished_at: NOW - 300, changes: { files: total, albums: ALBUMS.length } },
      },
      LIBRARY_STATS: libraryStats(),
      // most artists stay with a label; one album in four has none that is known, as in a real library
      LABELS: Object.fromEntries(ALBUMS.filter(a => a.id % 4).map(a => {
        const at = ARTIST_NAMES.indexOf(a.artist), names = FAKE.LABEL_NAMES;
        const once = { 5: 3, 14: 6, 23: 7, 33: 8, 42: 11 }[a.id];  // and some labels have a single album
        if (once) return [a.id, [names[once]]];
        return [a.id, [names[at * at % names.length], ...(a.id % 9 ? [] : [names[(at * at + 1) % names.length]])]];
      })),
    };
  }

  const api = { createDemoData };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.WaxDemoData = api;
})(typeof self !== 'undefined' ? self : this);
