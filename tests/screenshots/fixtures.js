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
  ['Neon Atlas', 'Kite Theory', 2020, 'FLAC 24/48', 'Techno'],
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
  folder: `Fake Music/${artist} - ${title}`,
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
    track_no: n + 1,
    disc_no: 0,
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
    { udn: 'uuid:fake-1', name: 'Living Room', manufacturer: 'Cambridge Audio', model: 'Evo 150', host: '10.0.0.20', selected: true, last_seen: NOW },
    { udn: 'uuid:fake-2', name: 'Studio', manufacturer: 'Cambridge Audio', model: 'CXN', host: '10.0.0.21', selected: false, last_seen: NOW },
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
    volume: 32, can_volume: true, error: '',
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

const LIBRARIES = {
  folders: [
    { name: '', path: '/music', display: '/volume1/music', primary: true, available: true, tracks: 12840 },
    { name: 'bandcamp', path: '/music2', display: '/music2', primary: false, available: true, tracks: 1204 },
  ],
  scan: { running: false, phase: 'idle', total: 0, done: 0, started_at: NOW - 400, finished_at: NOW - 300, error: '', changes: { files: 14044, albums: 1162 } },
};

/** Visualizer data in the server's format (server/spectrum.py): invented, smooth bands, louder in the bass. */
function spectrumBlob(duration) {
  const fps = 10, bands = 32, frames = Math.round(duration * fps);
  const buf = Buffer.alloc(14 + frames * bands);
  buf.write('WXS1', 0, 'latin1');
  buf.writeFloatLE(fps, 4);
  buf.writeUInt16LE(bands, 8);
  buf.writeUInt32LE(frames, 10);
  for (let f = 0; f < frames; f++) {
    for (let b = 0; b < bands; b++) {
      const v = 210 * Math.exp(-b / 16) * (0.65 + 0.35 * Math.sin(f / 6 + b / 2.5));
      buf[14 + f * bands + b] = Math.max(0, Math.min(255, Math.round(v)));
    }
  }
  return buf;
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

/** Mock every API wax-player calls. opts.player / opts.albums override the defaults. */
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
    if (/^\/api\/tracks\/\d+\/spectrum$/.test(p)) {
      return route.fulfill({ status: 200, contentType: 'application/octet-stream', body: spectrumBlob(221) });
    }
    if (m) return json(route, albumDetail(Number(m[1])));
    if (p === '/api/status') return json(route, { albums: albums.length, tracks: albums.length * 6, music_dir: '/music', scan: LIBRARIES.scan, album_info: { running: false } });
    if (p === '/api/player') return json(route, opts.player === null ? { ...player(), track: null, renderer: null, queue_length: 0 } : player(opts.player));
    if (p === '/api/player/queue') return json(route, queue());
    if (p === '/api/renderers') return json(route, RENDERERS);
    if (p === '/api/tags') return json(route, [{ tag: 'late night', count: 2 }, { tag: 'own on vinyl', count: 1 }]);
    if (p === '/api/liked/tracks') return json(route, tracksFor(ALBUMS[0]).slice(2, 3).map(t => ({ ...t, album_id: 1, album: ALBUMS[0].title, art_hash: ALBUMS[0].art_hash })));
    if (p === '/api/stats') return json(route, STATS);
    if (p === '/api/libraries') return json(route, LIBRARIES);
    if (p === '/api/search') {
      const tracks = tracksFor(ALBUMS[0]).concat(tracksFor(ALBUMS[8])).filter(t => t.title.toLowerCase().includes('paper'))
        .map(t => ({ ...t, album_id: 1, album: ALBUMS[0].title, art_hash: ALBUMS[0].art_hash }));
      return json(route, { query: url.searchParams.get('q'), tracks });
    }
    return json(route, { error: 'not mocked' }, 404);
  });
}

module.exports = { mockApi, ALBUMS };
