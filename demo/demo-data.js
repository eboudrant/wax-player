// The demo site's collection: demo/catalog.js (real albums, MusicBrainz data, CC0) turned into the same shape as the
// screenshot tests' fake data (demo/fake-data.js), so demo/fake-api.js serves either.
// The owner's part is invented and seeded, so every visitor starts from the same library: file formats, folders,
// date added, tags, likes and about two years of listening history. Covers come from the Cover Art Archive.
// Loaded with require() in Node and importScripts() in the service worker (as self.WaxDemoData).

(function (root) {
  function createDemoData(CATALOG, FAKE) {
    const NOW = Math.floor(Date.now() / 1000 / 86400) * 86400;  // today, so "recently added" and stats look current
    const DAY = 86400;

    // small deterministic random generator: the same library for every visitor
    let seed = 20261206;
    const rand = () => {
      seed = (seed * 1664525 + 1013904223) % 4294967296;
      return seed / 4294967296;
    };
    const pick = list => list[Math.floor(rand() * list.length)];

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
    const TAGS = ['desert island', 'sunday morning', 'late night', 'own on vinyl', 'road trip', 'dinner', 'headphones'];

    // the colour of some covers (server/covercolors.py), by the start of their release id: the demo has no server to look at the others
    const COVER_COLORS = {
      '03689b03': '#2084b3', '064fa38d': '#294c4b', '0ba087fc': '#b69d77', '0c727a84': '#b98246', '10600476': '#97834c', '1bba876e': '#c8bd30',
      '21d098df': '#a49c7e', '232ed2df': '#93729d', '23a92dc8': '#c96063', '29605d1d': '#594c8a', '2e6cec99': '#bb7e52', '3b1206b6': '#365139',
      '46c3472f': '#714f3d', '4d8ca766': '#b4423c', '4f2aadf4': '#598178', '554484cc': '#7c563b', '5fc810b6': '#c1989b', '8294645a': '#6a4131',
      '87b4a614': '#a4a58b', '8925c61b': '#8594b3', '89c1282b': '#f9fbdf', '9795c506': '#1d2e54', '9fe22563': '#aa9a68', 'a93dbb10': '#f37626',
      'bb059eb0': '#a5a083', 'c77121b6': '#8fb19a', 'd6e5c70c': '#dcd9bc', 'db2e5495': '#3f2128', 'e272a5ce': '#d9c690', 'f54d9c67': '#7e6574',
      'f96df5d2': '#cc4a4a',
    };

    const ALBUMS = [], TRACKS = new Map(), META = new Map();
    CATALOG.forEach((c, i) => {
      const id = i + 1;
      const [, label, codec, rate, bits] = format();
      const year = Number((c.date || '').slice(0, 4)) || 0;
      const tracks = c.tracks.map(([title, duration, disc], n) => ({ title, duration, disc }));
      const added = NOW - Math.floor(rand() * 3 * 365) * DAY - Math.floor(rand() * DAY);
      const tags = [];
      for (const t of TAGS) if (rand() < 0.07) tags.push(t);
      const album = {
        id, title: c.title, artist: c.artist, year, genre: c.genre, format: label,
        track_count: tracks.length, duration: tracks.reduce((s, t) => s + t.duration, 0), added_at: added,
        art_hash: `mb${String(id).padStart(4, '0')}`, cover_color: COVER_COLORS[c.release.slice(0, 8)] ?? null,
        folder: `${c.genre}/${c.artist.replace(/\//g, '-')} - ${c.title.replace(/\//g, '-')}${year ? ` (${year})` : ''}`,
        tags, liked: rand() < 0.1, plays: 0,
      };
      ALBUMS.push(album);
      META.set(id, { c, codec, rate, bits });
      let disc = 0, no = 0;
      TRACKS.set(id, tracks.map((t, n) => {
        if (t.disc !== disc) { disc = t.disc; no = 0; }
        no += 1;
        const ext = codec === 'aiff' ? 'aif' : codec;
        return {
          id: id * 1000 + n + 1, title: t.title, artist: c.artist, track_no: no, disc_no: t.disc, disc_title: c.title,
          duration: t.duration, codec, sample_rate: rate, bits,
          path: `${album.folder}/${t.disc ? `${t.disc}-` : ''}${String(no).padStart(2, '0')}.${ext}`,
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
    // start with the most played album in the queue
    const top = [...ALBUMS].sort((x, y) => y.plays - x.plays);

    const coverUrl = (hash, size) => {
      const id = Number(String(hash).replace(/^mb/, ''));
      const m = META.get(id);
      return m ? `https://coverartarchive.org/release/${m.c.release}/front-${size > 300 ? 500 : 250}` : null;
    };

    /** The same cover straight from the archive's store: its first service takes seconds to say where that is, so the catalog knows it (`cover`).
     * null: not known. It may lead to nothing once somebody replaces the cover there: `coverUrl` always leads to the one of now. */
    const coverNear = (hash, size) => {
      const c = META.get(Number(String(hash).replace(/^mb/, '')))?.c;
      return c?.cover ? `https://archive.org/download/mbid-${c.release}/mbid-${c.release}-${c.cover}_thumb${size > 300 ? 500 : 250}.jpg` : null;
    };

    function tracksFor(album) {
      return (TRACKS.get(album.id) || []).map(t => ({ ...t }));
    }

    // a likely set to group (the demo's fake API suggestions): two records of one series
    const idOf = title => ALBUMS.find(a => a.title === title)?.id;
    const ambient = [[idOf('Ambient 1: Music for Airports'), 'Music for Airports'], [idOf('Ambient 2: The Plateaux of Mirror'), 'The Plateaux of Mirror']];
    const SETS = ambient.every(([id]) => id) ? [{ place: 'Ambient/Brian Eno - Ambient', title: 'Ambient', artist: 'Brian Eno', year: 1978, discs: ambient }] : [];

    function albumDetail(id) {
      const a = ALBUMS.find(x => x.id === id) || ALBUMS[0];
      const { c } = META.get(a.id);
      return {
        ...a, path: `/volume1/music/${a.folder}`, tracks: tracksFor(a),
        discogs_url: c.discogs ? `https://www.discogs.com/${c.discogs}` : '', discogs_covers: false,  // the demo has no token
        info: {
          status: 'found', first_release_date: c.date, primary_type: 'Album', genres: c.tags,
          links: [{ type: 'MusicBrainz', url: `https://musicbrainz.org/release-group/${c.rg}` }],
        },
      };
    }

    function coverCandidates(source, albumId) {
      const a = ALBUMS.find(x => x.id === Number(albumId));
      if (!a) return [];
      const url = coverUrl(a.art_hash, 500);
      if (source === 'files') return [{ source, label: 'folder.jpg', detail: '', digest: a.art_hash, thumb: `/art/${a.art_hash}-300.jpg` }];
      if (source === 'musicbrainz') return [{ source, label: a.title, detail: `${a.year} · Cover Art Archive`, thumb: coverUrl(a.art_hash, 250), url }];
      return [];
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
      const formats = [...group(({ t }) => t.codec.toUpperCase().replace('AIFF', 'AIFF'))].map(([label, v]) => ({ label, tracks: v.length, size: size(v), duration: dur(v) }));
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
      { id: 'demo-playlist-0001', name: 'Sunday morning', changed: NOW - 7200, tracks: nth(top.slice(0, 14), 1) },
      { id: 'demo-playlist-0002', name: 'For the train', changed: NOW - 3 * 86400, tracks: nth(top.slice(6, 15), 0) },
      { id: 'demo-playlist-0003', name: 'Rain on the roof', changed: NOW - 9 * 86400, tracks: nth(top.slice(10, 18), 2) },
      { id: 'demo-playlist-0004', name: 'Old favourites', changed: NOW - 40 * 86400, deleted_at: NOW - 5 * 86400, tracks: nth(top.slice(2, 7), 0) },
    ];
    return {
      PODCASTS: FAKE.PODCASTS, PODCAST_PLACES: FAKE.PODCAST_PLACES, PODCAST_FOUND: FAKE.PODCAST_FOUND, PLAYLISTS, NOW, ALBUMS, SETS, tracksFor, albumDetail, coverCandidates, waveformJson, metersJson: FAKE.metersJson, coverUrl, coverNear, coverSvg: FAKE.coverSvg,
      HISTORY, START_ALBUMS: [top[0].id, top[1].id],
      RENDERERS: FAKE.RENDERERS,
      LIBRARIES: {
        folders: [{ name: '', path: '/music', display: '/volume1/music', primary: true, available: true, tracks: total }],
        scan: { ...FAKE.LIBRARIES.scan, started_at: NOW - 400, finished_at: NOW - 300, changes: { files: total, albums: ALBUMS.length } },
      },
      LIBRARY_STATS: libraryStats(),
    };
  }

  const api = { createDemoData };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.WaxDemoData = api;
})(typeof self !== 'undefined' ? self : this);
