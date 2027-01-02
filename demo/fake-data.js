// Fake data shared by the screenshot tests (tests/screenshots/fixtures.js) and the demo site (demo/sw.js).
// Every album, artist, track, device and text here is invented.
// Loaded with require() in Node and with importScripts() in the demo's service worker (as self.WaxFakeData).

(function (root) {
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
  cover_color: ['', '#3f5f9e', '#a8552f', '', '#4a7a55', '#8a4a78', '', '#3d7f86', '#b08a3c', '', '#94434a', '#5b5a9c'][i],  // '': a black and white one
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
    listened: album.id === 1 ? [5, 3, 4, 1, 1, 0][n] * (180 + n * 41) : 0,  // seconds heard, all listens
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
    { type: 'Discogs', url: 'https://www.discogs.com/master/1' },
    { type: 'Review', url: 'https://example.org/review' },
  ],
  wikipedia_lang: 'en',
  wikipedia_url: 'https://en.wikipedia.org/wiki/Example',
};

function albumDetail(id) {
  const a = ALBUMS.find(x => x.id === id) || ALBUMS[0];
  const tracks = tracksFor(a);
  return { ...a, path: `/volume1/music/${a.folder}`, tracks, listened: tracks.reduce((n, t) => n + t.listened, 0), info: a.id === 1 ? INFO : { status: 'not_found' },
    discogs_url: a.id <= 2 ? `https://www.discogs.com/master/${a.id}` : '', discogs_covers: true };
}

// a likely set: discs of one set shown as separate albums (demo/fake-api.js suggestions)
const SETS = [{ place: 'Fake Music/The Quiet Harbour - Tides', title: 'Tides', artist: 'The Quiet Harbour', year: 2022, discs: [[1, 'Paper Lanterns'], [9, 'Slow Weather']] }];

const RENDERERS = {
  renderers: [
    { udn: 'uuid:fake-1', name: 'Living Room', manufacturer: 'Fernhill Audio', model: 'Stream 2', host: '10.0.0.20', selected: true, last_seen: NOW, max_volume: 50, power: 'on', playing: true,
      meters: { delay_ms: 40, power_w: 150, sensitivity: 100 }, levelling: true, idle_sleep: 20, ask_test: false, tested: null,
      certified: { status: 'certified', people: 3, firmware: ['v1.4'], not_ok: { gapless: 'gap' }, url: 'https://github.com/eboudrant/wax-player-certified' }, capabilities: { volume: '', levelling: '', standby: true, gapless: true, seek: true, formats: ['flac', 'mp3', 'wav', 'aiff'] } },
    { udn: 'uuid:fake-2', name: 'Studio', manufacturer: 'Fernhill Audio', model: 'Mini', host: '10.0.0.21', selected: false, last_seen: NOW, max_volume: 100, power: 'standby', playing: false,
      meters: { delay_ms: 0, power_w: 150, sensitivity: 100 }, levelling: false, idle_sleep: 20, ask_test: false, tested: null, certified: null, capabilities: { volume: '', levelling: '', standby: true, gapless: true, seek: true, formats: ['flac', 'mp3', 'wav', 'aiff'] } },
  ],
  selected: 'uuid:fake-1', queue_mode: 'device', queue_auto: false, searching: false, last_search: NOW, filter: '', listener_error: '',
};

function player(opts = {}) {
  const a = ALBUMS[0];
  const t = tracksFor(a)[1];
  return {
    zone: RENDERERS.renderers[0].udn,
    renderer: RENDERERS.renderers[0],
    transport: 'PLAYING', playing: true, external: false, incognito: false,
    track: { id: t.id, title: t.title, artist: t.artist, album: a.title, album_id: a.id, art_hash: a.art_hash, duration: t.duration, liked: false },
    position: 83, index: 1, queue_length: 8, queue_version: 3, has_next: true, has_previous: true, repeat: 'off', shuffle: false,
    volume: 32, can_volume: true, max_volume: 50, connected: true, standby: false, can_sleep: true, sleep: null, error: '',
    volume_db: -10, meters: { delay_ms: 0, power_w: 150, sensitivity: 100 }, clock: null, server_time: NOW,
    levelling: { on: true, gain_db: -3.5, status: 'ready' },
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

// lyrics: invented words, as all of it. A line every few seconds, two at the same time, and a part without words; or the same without times
const WORDS = ['The harbour lamps are burning low', 'I left my coat beside the door', 'And all the boats come home by morning', 'With paper sails and empty nets', 'You count the windows on the hill\nDu zählst die Fenster auf dem Hügel',
  'I count the steps back to your street', '', 'The tide has somewhere else to be', 'So leave the kettle and the key', 'There is a light in every window', 'And none of them was lit for me', 'We mend the nets, we name the stars',
  'The lamps go down, the boats are in, and nobody is left to sing the last of it'];
function lyrics(duration, kind = 'synced') {
  if (kind === 'plain') return { kind, lines: WORDS.map(w => ({ text: w.split('\n')[0] })) };
  const lines = [];
  for (let at = 62.5, i = 0; at < duration - 10; i++) {
    const text = WORDS[i % WORDS.length];
    lines.push({ at, text });
    at += text ? 6 : 12;
  }
  return { kind, lines };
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
  scan: { running: false, phase: 'idle', total: 0, done: 0, started_at: NOW - 400, finished_at: NOW - 300, error: '', changes: { files: 14044, albums: 1162 },
    check_min: 5, arriving: { folders: 0, albums: [] } },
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

/** Sound levels in the server's format (server/meters.py) for the VU meters: invented, a beat at 120 bpm over a slow
 *  swell, the right side a little apart from the left. 4 bytes a frame (RMS L, RMS R, peak L, peak R), (dBFS + 60) * 4. */
function metersJson(duration, seed = 0) {
  const rate = 20;
  const frames = Math.max(1, Math.round(duration * rate));
  let s = seed * 7919 + 101;
  const r = () => { s = (s * 1103515245 + 12345) % 2147483648; return s / 2147483648; };
  const enc = db => Math.max(0, Math.min(255, Math.round((db + 60) * 4)));
  let bin = '';
  for (let i = 0; i < frames; i++) {
    const t = i / rate;
    const beat = Math.exp(-((t % 0.5) / 0.12)) * 6;  // a kick every half second
    const swell = 4 * Math.sin(t / 9 + seed);
    const fade = Math.min(1, t / 4, (duration - t) / 6);
    for (const side of [0, 1]) {
      const rms = -16 + swell + beat + (r() - 0.5) * 3 + side * (Math.sin(t * 1.3) * 1.5) - (1 - Math.max(0, fade)) * 30;
      bin += String.fromCharCode(enc(rms));
    }
    const peak = -21 + swell + beat + 8;  // near full scale only on the loudest beats: the lamp lights now and then
    bin += String.fromCharCode(enc(peak + r() * 2.5)) + String.fromCharCode(enc(peak - 0.5 + r() * 2.5));
  }
  return { rate, duration, frames, levels: btoa(bin) };
}

/** The History tab: invented listens, newest first (today, yesterday, earlier), with each way a listen ends. */
function historyItems() {
  const rows = [
    [1, 2, 'playing', 83, 0], [1, 1, 'finished', 180, 300], [3, 4, 'skipped', 41, 2400], [3, 3, 'finished', 262, 2700],
    [7, 2, 'stopped', 133, 86400 + 3600], [7, 1, 'finished', 180, 86400 + 4000], [5, 6, 'finished', 385, 86400 + 4800],
    [2, 3, 'skipped', 12, 3 * 86400], [12, 1, 'finished', 180, 3 * 86400 + 600],
  ];
  return rows.map(([albumId, n, outcome, position, ago], i) => {
    const a = ALBUMS[albumId - 1];
    const t = tracksFor(a)[n - 1];
    return {
      id: 500 - i, title: t.title, artist: t.artist, album: a.title, duration: t.duration, started_at: NOW - ago - position, ended_at: NOW - ago,
      position, listened: position, outcome, renderer: 'Living Room', track_id: t.id, album_id: a.id, art_hash: a.art_hash,
    };
  });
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
  if (source === 'discogs') return online(4, 'Paper Moons', '1999 · UK · LP, Album');
  if (source === 'apple') return online(2, 'Paper Moons (Deluxe)', 'Example Artist · 2019');
  return [];
}

/** An invented listening history for the screenshot of the detailed stats (not used by the demo site, which has its
 *  own): about two months of evening and weekend sessions, [track id, ended at, outcome, position]. */
function listenHistory() {
  let seed = 7;
  const rand = () => (seed = (seed * 1664525 + 1013904223) % 4294967296) / 4294967296;
  const out = [];
  for (let d = 60; d >= 1; d--) {
    if (rand() < 0.25) continue;
    const day = NOW - (NOW % 86400) - d * 86400;
    const weekend = new Date(day * 1000).getUTCDay() % 6 === 0;
    let t = day + (weekend ? [10, 15, 21][Math.floor(rand() * 3)] : [8, 20, 21, 22][Math.floor(rand() * 4)]) * 3600;
    const album = ALBUMS[Math.floor(Math.pow(rand(), 2) * ALBUMS.length)];
    for (const tr of tracksFor(album)) {
      const r = rand();
      const [outcome, pos] = r < 0.82 ? ['finished', tr.duration] : r < 0.95 ? ['skipped', Math.round(tr.duration * 0.2)] : ['stopped', Math.round(tr.duration * 0.6)];
      out.push([tr.id, t + pos, outcome, pos]);
      t += pos + 2;
      if (outcome === 'stopped') break;
    }
  }
  return out;
}

// each person's own lists (server/playlists.py): tracks by their number, or what is still known of one whose file is gone
const PLAYLISTS = [
  { id: 'fake-playlist-0001', name: 'Sunday morning', changed: NOW - 7200, tracks: [101, 203, 305, 402, 104, { title: 'Lamp Oil', artist: 'Mara Quist', album: 'Small Hours', duration: 214 }, 501, 101] },
  { id: 'fake-playlist-0002', name: 'For the train', changed: NOW - 3 * 86400, tracks: [601, 602, 703] },
  { id: 'fake-playlist-0003', name: 'To listen to again', changed: NOW - 9 * 86400, tracks: [] },
  { id: 'fake-playlist-0004', name: 'Old favourites', changed: NOW - 40 * 86400, deleted_at: NOW - 5 * 86400, tracks: [801, 902] },
];

// podcasts (server/podcasts.py): all of them invented, and so is what is said in them. Each episode: [title, days ago, seconds, notes]; [podcast,
// how many of its episodes ago, position or true for played] is how far the first person got
const HOUR = 3600;
const PODCASTS = [
  { id: 1, title: 'Night Drive', author: 'Otto Brandt', host: 'nightdrive.example', art_hash: 'fakepodcast00003', cover_color: '#3f5f9e',
    about: 'Two hours of slow electronic music for an empty road, every second Saturday.\nMixed in one take.',
    episodes: [
      ['Night Drive 212: Ring road, no traffic', 2, 2 * HOUR + 2400, 'The last one of the year. It begins almost without a beat and takes its time.\n\nWith a long middle part by Mara Quist, recorded in her kitchen.'],
      ['Night Drive 211: Rain on the tunnel roof', 16, 2 * HOUR + 1860, 'Wet streets, long reverbs and one song with words.'],
      ['Night Drive 210: The coast road', 30, 2 * HOUR + 2220, 'Windows down, although it is far too cold for that.'],
      ['Night Drive 209: Petrol station at four', 44, 2 * HOUR + 1500, 'The quiet hour, when even the lights hum.'],
      ['Night Drive 208: Fog lights', 58, 2 * HOUR + 2040, 'Slower than usual.'],
      ...Array.from({ length: 60 }, (_, i) => [`Night Drive ${207 - i}`, 72 + 14 * i, 2 * HOUR + ((i * 420) % 2400), 'Two hours, one take.']),
    ] },
  { id: 2, title: 'Small Rooms', author: 'Ida Lund', host: 'smallrooms.example', art_hash: 'fakepodcast00006', cover_color: '#4a7a55',
    about: 'Concerts for thirty people, and a talk afterwards.',
    episodes: [
      ['A piano in the stairwell', 5, 3180, 'Every door open, on six floors.'],
      ['The bakery, before it opens', 33, 2820, 'You can hear the oven.'],
      ['Three cellos and a radiator', 61, 3540, 'We could not turn it off, so they tuned to it.'],
    ] },
  { id: 3, title: 'The Harbour Hour', author: 'Radio Sandvik', host: 'sandvik.example', art_hash: 'fakepodcast00009', cover_color: '#b08a3c',
    about: 'Stories from people who work by the water.',
    episodes: [
      ['The Harbour Hour - The last pilot boat', 1, 2280, 'Forty years of climbing up the side of other people\'s ships.', 'The last pilot boat'],
      ['The Harbour Hour - Who paints the buoys?', 8, 2100, 'Two people, one small crane, and a lot of red.', 'Who paints the buoys?'],
      ['The Harbour Hour - Fog, explained by a fog horn', 15, 1980, '', 'Fog, explained by a fog horn'],
      ['The Harbour Hour - Ice in the locks', 22, 2460, 'The winter of the long queue.', 'Ice in the locks'],
      ['The Harbour Hour - Rope, and when to trust it', 29, 2220, 'A knot is a promise.', 'Rope, and when to trust it'],
    ] },
  { id: 4, title: 'Two Turntables, One Kitchen', author: 'Jo and Fen', host: 'twoturntables.example', art_hash: 'fakepodcast00012', cover_color: '#8a4a78', trouble: true,
    about: 'Friends play each other records that the other one will not like.',
    episodes: [
      ['Songs our neighbours complained about', 41, 4260, 'Sorry again.'],
      ['Only B-sides', 69, 3960, 'Rules are rules.'],
    ] },
];
const PODCAST_PLACES = [[1, 1, 2 * HOUR + 1860 - 4320], [1, 2, true], [1, 3, true], [2, 0, 1260], [2, 1, true], [2, 2, true], [3, 1, true], [4, 0, true]];
// what "Add a podcast" finds, whatever the link
const PODCAST_FOUND = { id: 5, title: 'Field Notes from the Attic', author: 'Bea Ostrander', host: 'attic.example', art_hash: 'fakepodcast00005', cover_color: '#94434a',
  about: 'Old tapes from one attic, one box at a time.',
  episodes: [['Box 14: birthday songs', 3, 1920, 'Seven birthdays, one tape.'], ['Box 13: the neighbour\'s piano', 17, 2340, 'Through the wall, as always.'], ['Box 12: rain, labelled rain', 31, 1500, 'It is rain.']] };

// record labels, all invented: an album -> the names of its own
const LABEL_NAMES = ['Kettledrum & Moth', 'Ninth Umbrella Records', 'Lopsided Lantern', 'Ferrywhistle', 'Marmalade Signal Works', 'Tin Weathercock', 'Cardboard Observatory',
  'Snail Post Recordings', 'Upstairs Turnip', 'Gooseberry Telegraph', 'Slow Escalator Editions', 'Seventh Teaspoon'];
const LABELS = { 1: [LABEL_NAMES[0]], 2: [LABEL_NAMES[1], LABEL_NAMES[2]], 3: [LABEL_NAMES[0]], 5: [LABEL_NAMES[1]], 6: [LABEL_NAMES[0]], 8: [LABEL_NAMES[3]], 9: [LABEL_NAMES[4]], 12: [LABEL_NAMES[2]] };

const api = { lyrics, LABEL_NAMES, LABELS, PODCASTS, PODCAST_PLACES, PODCAST_FOUND, PLAYLISTS, historyItems, listenHistory, NOW, PALETTES, ALBUMS, TRACK_TITLES, tracksFor, INFO, albumDetail, RENDERERS, player, queue, STATS, LIBRARY_STATS, LIBRARIES, SETS, waveformJson, metersJson, coverSvg, coverCandidates };
if (typeof module !== 'undefined' && module.exports) module.exports = api;
else root.WaxFakeData = api;
})(typeof self !== 'undefined' ? self : this);
