// Fake data for the screenshot tests: every album, artist, track and text here is invented.
// The whole API is mocked with page.route(), so no real library is ever involved.

const NOW = Date.parse('2026-12-01T12:00:00Z') / 1000;

const PALETTES = [
  ['#3b2f5e', '#e0a96d'], ['#14423a', '#9fd8cb'], ['#5c1f2b', '#f2b880'], ['#20304f', '#8fb3ff'],
  ['#4a3a14', '#f4d35e'], ['#2d2d2d', '#bdbdbd'], ['#3d1f4a', '#ff9ecd'], ['#173a52', '#ffd6a5'],
  ['#402d0f', '#fddcb1'], ['#1f4d2b', '#c8f7a1'], ['#4b1d1d', '#ffb4a2'], ['#25264d', '#b8c0ff'],
];

const RAW = [
  ['Paper Lanterns', 'The Quiet Harbour', 2019, 'FLAC 16/44.1', 'Ambient'],
  ['Night Ferry', 'Mara Lindqvist', 2021, 'FLAC 24/96', 'Electronic'],
  ['Glass Orchard', 'Velvet Static', 2015, 'FLAC 16/44.1', 'Shoegaze'],
  ['Copper Skies', 'Otto Brandt Trio', 1998, 'FLAC 16/44.1', 'Jazz'],
  ['Low Tide Radio', 'Sunday Circuits', 2023, 'AIFF 24/44.1', 'House'],
  ['Small Hours', 'June Okafor', 2012, 'MP3', 'Soul'],
  ['Neon Atlas', 'Kite Theory', 2020, 'FLAC 24/48', 'Techno, Electronic'],
  ['Field Recordings Vol. 2', 'Various Artists', 2017, 'WAV', 'Compilation'],
  ['Slow Weather', 'The Quiet Harbour', 2022, 'FLAC 16/44.1', 'Ambient'],
  ['Midnight Bakery', 'Lumen & Rye', 2009, 'FLAC 16/44.1', 'Trip hop'],
  ['Orbit Songs', 'Astrid Vale', 2016, 'MP3', 'Pop'],
  ['Harbour Lights', 'Pell Mell Brass', 1994, 'FLAC 16/44.1', 'Funk'],
];

const ALBUMS = RAW.map(([title, artist, year, format, genre], i) => ({
  id: i + 1,
  title,
  artist,
  year,
  genre,
  format,
  track_count: 6,
  duration: 2400 + i * 137,
  added_at: NOW - i * 86400,
  art_hash: `fake${String(i).padStart(12, '0')}`,
  // a few albums sit deeper, so the Folders tab has folders to show
  folder: [4, 6].includes(i) ? `Fake Music/Club/${artist} - ${title}` : i === 11 ? `Vinyl Rips/${artist} - ${title}` : `Fake Music/${artist} - ${title}`,
  tags: i === 0 ? ['late night', 'own on vinyl'] : i === 2 ? ['late night'] : [],
  liked: i === 0 || i === 4,
  plays: [14, 3, 9, 0, 6, 0, 2, 0, 1, 0, 0, 4][i],
}));

const TRACK_TITLES = ['Harbour Lights Out', 'The Long Way Round', 'Paper Boats', 'Kettle Song', 'Northern Window', 'Last Tram Home'];

function tracksFor(album) {
  return TRACK_TITLES.map((t, n) => ({
    id: album.id * 100 + n + 1,
    title: album.id === 8 ? `${t} (field mix)` : t,
    artist: album.id === 8 ? ['Nell Arbor', 'Quill', 'Tomas Reyes', 'The Lowlands', 'Ima Sato', 'Birch'][n] : album.artist,
    // album 10 is a box set of three singles: each disc keeps its own title
    track_no: album.id === 10 ? (n % 2) + 1 : n + 1,
    disc_no: album.id === 10 ? Math.floor(n / 2) + 1 : 0,
    disc_title: album.id === 10 ? ['Harbour Lights', 'Paper Moons', 'Low Tide'][Math.floor(n / 2)] : album.title,
    duration: 180 + n * 41,
    codec: 'flac', sample_rate: 44100, bits: 16,
    path: `${album.folder}/0${n + 1}.flac`,
    liked: album.id === 1 && n === 2,
    plays: album.id === 1 ? [5, 3, 4, 1, 1, 0][n] : 0,
  }));
}

const INFO = {
  status: 'found',
  first_release_date: '2019-03-08',
  primary_type: 'Album',
  genres: ['ambient', 'downtempo', 'chamber pop'],
  lead: 'Paper Lanterns is the second studio album by the fictional trio The Quiet Harbour. It was recorded over one winter in a converted boathouse.\n\nIt is used here only as sample text for the screenshot tests.',
  sections: [
    { title: 'Background', text: 'The trio wrote most of the songs on a borrowed harmonium.' },
    { title: 'Critical reception', text: 'Imaginary critics praised its warmth and restraint.' },
  ],
  links: [
    { type: 'MusicBrainz', url: 'https://musicbrainz.org/' },
    { type: 'Discogs', url: 'https://www.discogs.com/' },
    { type: 'Review', url: 'https://example.org/review' },
  ],
  wikipedia_lang: 'en',
  wikipedia_url: 'https://en.wikipedia.org/wiki/Example',
};

function albumDetail(id) {
  const a = ALBUMS.find(x => x.id === id) || ALBUMS[0];
  return { ...a, path: `/volume1/music/${a.folder}`, tracks: tracksFor(a), info: a.id === 1 ? INFO : { status: 'not_found' } };
}

const RENDERERS = {
  renderers: [
    { udn: 'uuid:fake-1', name: 'Living Room', manufacturer: 'Cambridge Audio', model: 'Evo 150', host: '10.0.0.20', selected: true, last_seen: NOW, max_volume: 50 },
    { udn: 'uuid:fake-2', name: 'Studio', manufacturer: 'Cambridge Audio', model: 'CXN', host: '10.0.0.21', selected: false, last_seen: NOW, max_volume: 100 },
  ],
  selected: 'uuid:fake-1', searching: false, last_search: NOW, filter: 'cambridge', listener_error: '',
};

function player(opts = {}) {
  const a = ALBUMS[0];
  const t = tracksFor(a)[1];
  return {
    renderer: RENDERERS.renderers[0],
    transport: 'PLAYING', playing: true, external: false,
    track: { id: t.id, title: t.title, artist: t.artist, album: a.title, album_id: a.id, art_hash: a.art_hash, duration: t.duration, liked: false },
    position: 83, index: 1, queue_length: 8, queue_version: 3, has_next: true, has_previous: true,
    volume: 32, can_volume: true, max_volume: 50, connected: true, error: '',
    ...opts,
  };
}

function queue() {
  const items = [...tracksFor(ALBUMS[0]), ...tracksFor(ALBUMS[1]).slice(0, 2)].map((t, pos) => {
    const album = pos < 6 ? ALBUMS[0] : ALBUMS[1];
    return { pos, entry: pos + 1, id: t.id, title: t.title, artist: t.artist, duration: t.duration, album_id: album.id, album: album.title, art_hash: album.art_hash, current: pos === 1 };
  });
  return { index: 1, version: 3, items };
}

const STATS = {
  days: null,
  totals: { plays: 39, seconds: 9180, tracks: 21, albums: 7, artists: 6, first: NOW - 30 * 86400 },
  top_albums: ALBUMS.filter(a => a.plays).sort((x, y) => y.plays - x.plays).map(a => ({ album: a.title, plays: a.plays, id: a.id, artist: a.artist, art_hash: a.art_hash })),
  top_tracks: tracksFor(ALBUMS[0]).slice(0, 5).map((t, i) => ({ title: t.title, artist: t.artist, album: ALBUMS[0].title, plays: 5 - i, id: t.id, album_id: 1, art_hash: ALBUMS[0].art_hash })),
  top_artists: [
    { artist: 'The Quiet Harbour', plays: 15, tracks: 8 }, { artist: 'Velvet Static', plays: 9, tracks: 5 },
    { artist: 'Sunday Circuits', plays: 6, tracks: 4 }, { artist: 'Pell Mell Brass', plays: 4, tracks: 3 },
  ],
  recent: tracksFor(ALBUMS[0]).slice(0, 4).map((t, i) => ({ title: t.title, artist: t.artist, album: ALBUMS[0].title, played_at: NOW - (i + 1) * 1800, id: t.id, album_id: 1, art_hash: ALBUMS[0].art_hash })),
};

const LIBRARY_STATS = {
  totals: { albums: 1162, tracks: 14044, artists: 2210, size: 412.6e9, duration: 3.9e6, folders: 2 },
  formats: [
    { label: 'FLAC', tracks: 8120, size: 301.2e9, duration: 2.2e6 }, { label: 'MP3', tracks: 5210, size: 44.0e9, duration: 1.4e6 },
    { label: 'AIFF', tracks: 590, size: 55.1e9, duration: 0.25e6 }, { label: 'WAV', tracks: 124, size: 12.3e9, duration: 0.05e6 },
  ],
  quality: [{ label: 'Hi-res', count: 1510 }, { label: 'CD quality', count: 7324 }, { label: 'Lossy', count: 5210 }],
  resolutions: [{ label: '16 bit / 44.1 kHz', count: 7200 }, { label: '24 bit / 96 kHz', count: 610 }, { label: '24 bit / 44.1 kHz', count: 540 }],
  decades: [{ label: '1970s', count: 14 }, { label: '1980s', count: 40 }, { label: '1990s', count: 310 }, { label: '2000s', count: 420 }, { label: '2010s', count: 200 }, { label: '2020s', count: 150 }, { label: 'Unknown', count: 28 }],
  added: [{ label: '2024', count: 520 }, { label: '2025', count: 380 }, { label: '2026', count: 262 }],
  genres: [{ label: 'Electronic', count: 340 }, { label: 'Ambient', count: 90 }, { label: 'Jazz', count: 60 }, { label: 'Soul', count: 41 }],
  artists: [{ label: 'The Quiet Harbour', count: 22 }, { label: 'Velvet Static', count: 17 }, { label: 'Kite Theory', count: 12 }],
  folders: [{ display: '/volume1/music', tracks: 12840, size: 380.1e9, available: true }, { display: '/music2', tracks: 1204, size: 32.5e9, available: true }],
  yours: { liked_albums: 2, liked_tracks: 1, tagged_albums: 2, never_played: 1101, no_cover: 31, info_found: 849, info_pending: 0 },
  biggest_albums: [1, 2, 3].map(id => ({ id, title: ALBUMS[id - 1].title, artist: ALBUMS[id - 1].artist, art_hash: ALBUMS[id - 1].art_hash, size: (14 - id) * 1e9 })),
  longest_album: { id: 4, title: ALBUMS[3].title, artist: ALBUMS[3].artist, art_hash: ALBUMS[3].art_hash, duration: 22 * 3600 },
  longest_track: { title: 'A Very Long Mix', duration: 4 * 3600, album: { id: 5, title: ALBUMS[4].title, artist: ALBUMS[4].artist, art_hash: ALBUMS[4].art_hash, duration: 4 * 3600 } },
};

const LIBRARIES = {
  folders: [
    { name: '', path: '/music', display: '/volume1/music', primary: true, available: true, tracks: 12840 },
    { name: 'bandcamp', path: '/music2', display: '/music2', primary: false, available: true, tracks: 1204 },
  ],
  scan: { running: false, phase: 'idle', total: 0, done: 0, started_at: NOW - 400, finished_at: NOW - 300, error: '', changes: { files: 14044, albums: 1162 } },
};

/** Waveform in the server's format (server/waveform.py): invented, a quiet intro, a louder middle, a fade out. */
function waveformJson(duration) {
  const points = Array.from({ length: 1000 }, (_, i) => {
    const x = i / 1000;
    const shape = x < 0.1 ? 0.45 + x * 3 : x > 0.85 ? 0.75 - (x - 0.85) * 4 : 0.75 + 0.2 * Math.sin(x * 9);
    return Math.max(0, Math.min(255, Math.round(255 * shape * (0.82 + 0.18 * Math.sin(i * 1.7)))));
  });
  return { duration, points };
}

function coverSvg(hash) {
  const n = parseInt(hash.slice(-2), 10) || 0;
  const [a, b] = PALETTES[n % PALETTES.length];
  return `<svg xmlns="http://www.w3.org/2000/svg" width="300" height="300" viewBox="0 0 300 300">
    <defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="${a}"/><stop offset="1" stop-color="${b}"/></linearGradient></defs>
    <rect width="300" height="300" fill="url(#g)"/>
    <circle cx="${90 + (n * 37) % 120}" cy="${100 + (n * 53) % 100}" r="${40 + (n * 11) % 50}" fill="${b}" opacity="0.35"/>
    <rect x="24" y="240" width="${120 + (n * 13) % 120}" height="10" fill="${a}" opacity="0.6"/></svg>`;
}

// made-up cover candidates, one source at a time (the picker asks each source separately)
function coverCandidates(source) {
  const online = (n, label, detail) => Array.from({ length: n }, (_, i) => ({
    source, label: `${label}${n > 1 ? ` ${i + 1}` : ''}`, detail,
    thumb: `https://coverartarchive.org/release/fake/${source}00000000${i}`, url: `https://coverartarchive.org/release/fake/${source}-${i}`,
  }));
  if (source === 'files') return [{ source, label: 'folder.jpg', detail: '', digest: 'fake000000000000', thumb: '/art/fake000000000000-300.jpg' }];
  if (source === 'musicbrainz') return online(3, 'Paper Moons', '1999 · UK · CD');
  if (source === 'apple') return online(2, 'Paper Moons (Deluxe)', 'Example Artist · 2019');
  return [];
}

/** Mock every API wax-player calls. opts.player / opts.albums / opts.status override the defaults; opts.setup shows the
 *  first-run wizard with that state. */
async function mockApi(page, opts = {}) {
  await page.clock.setFixedTime(new Date(NOW * 1000));
  const albums = opts.albums || ALBUMS;
  const json = (route, body, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });

  await page.route('**/art/**', route => {
    const name = new URL(route.request().url()).pathname.split('/').pop();
    return route.fulfill({ status: 200, contentType: 'image/svg+xml', body: coverSvg(name.split('-')[0]) });
  });
  await page.route('**/api/**', route => {
    const url = new URL(route.request().url());
    const p = url.pathname;
    const m = p.match(/^\/api\/albums\/(\d+)$/);
    if (p === '/api/albums') return json(route, albums);
    if (/^\/api\/tracks\/\d+\/waveform$/.test(p)) return json(route, waveformJson(221));
    if (m) return json(route, albumDetail(Number(m[1])));
    if (p === '/api/status') return json(route, { albums: albums.length, tracks: albums.length * 6, music_dir: '/music', scan: LIBRARIES.scan, album_info: { running: false }, ...opts.status });
    if (p === '/api/player') return json(route, opts.player === null ? { ...player(), track: null, renderer: null, queue_length: 0 } : player(opts.player));
    if (p === '/api/player/queue') return json(route, queue());
    if (p === '/api/player/art') return route.fulfill({ status: 200, contentType: 'image/svg+xml', body: coverSvg('fake000000000007') });
    if (p === '/api/renderers') return json(route, RENDERERS);
    if (p === '/api/tags') return json(route, [{ tag: 'late night', count: 2 }, { tag: 'own on vinyl', count: 1 }]);
    if (p === '/api/liked/tracks') return json(route, tracksFor(ALBUMS[0]).slice(2, 3).map(t => ({ ...t, album_id: 1, album: ALBUMS[0].title, art_hash: ALBUMS[0].art_hash })));
    if (p === '/api/stats/library') return json(route, LIBRARY_STATS);
    const cv = p.match(/^\/api\/albums\/(\d+)\/covers$/);
    if (cv) return json(route, { candidates: coverCandidates(url.searchParams.get('source')) });
    if (p === '/api/covers/image') return route.fulfill({ status: 200, contentType: 'image/svg+xml', body: coverSvg(url.searchParams.get('u').slice(-16)) });
    const ch = p.match(/^\/api\/albums\/(\d+)\/cover$/);
    if (ch) return json(route, { ...albumDetail(Number(ch[1])), art_hash: 'fake000000000011', cover_source: 'musicbrainz' });
    if (p === '/api/stats') return json(route, STATS);
    if (p === '/api/libraries') return json(route, LIBRARIES);
    if (p === '/api/setup') {
      return json(route, opts.setup ? { needed: true, folders: [], metadata_online: true, metadata_online_locked: false, version: 'dev', ...opts.setup } : { needed: false });
    }
    if (p === '/api/fs') return json(route, { path: '/music', parent: '/', folders: ['Fake Music', 'Live Sets', 'Vinyl Rips'] });
    if (p === '/api/tracks') {
      const key = { title: 'title', artist: 'artist', album: 'album', duration: 'duration', plays: 'plays' }[url.searchParams.get('sort')] || 'artist';
      const desc = url.searchParams.get('desc') === '1';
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

module.exports = { mockApi, ALBUMS };
