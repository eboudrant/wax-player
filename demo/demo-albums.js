// The demo site's albums: three real recordings that their artists let others use (demo/demo-music/, CC BY 4.0), each of them many times, so that
// there is something to scroll. Each time it has a number after its name and a cover of its own, drawn here: the artists' covers are not used.
// Its page says that it is the same album again, whose music it is and by what licence.
// Loaded with require() in Node and importScripts() in the service worker (as self.WaxDemoAlbums), after demo-levels.js.
(function (root) {
  const PIECES = typeof module !== 'undefined' && module.exports ? require('./demo-levels.js') : root.WaxDemoLevels;
  const CREDITS = 'https://github.com/eboudrant/wax-player/blob/main/demo/demo-music/v2/CREDITS.md';
  const LICENCE = { type: 'CC BY 4.0', url: 'https://creativecommons.org/licenses/by/4.0/' };

  // tracks: the piece, and which of the album's twenty times stands in the playlist "Demo mix" (no cover there is like the one before)
  const REAL = [
    { title: 'Goldberg Variations', artist: 'Kimiko Ishizaka', genre: 'Classical', date: '2012', tags: ['classical'],
      by: 'By Johann Sebastian Bach, BWV 988. Played by Kimiko Ishizaka, piano.',
      page: 'https://kimikoishizaka.bandcamp.com/album/j-s-bach-open-goldberg-variations-bwv-988-piano',
      tracks: [['aria', 13], ['variatio-1', 10], ['variatio-4', 14], ['variatio-5', 16], ['variatio-19', 9], ['variatio-22', 7]] },
    { title: 'Reappear', artist: 'Chris Zabriskie', genre: 'Ambient', date: '2012', tags: ['ambient'],
      by: 'By Chris Zabriskie. © 2012 Chris Zabriskie.',
      page: 'https://chriszabriskie.bandcamp.com/album/reappear',
      tracks: [['readers-do-you-read', 14], ['is-that-you-or-are-you-you', 12]] },
    { title: 'The Well-Tempered Clavier', artist: 'Kimiko Ishizaka', genre: 'Classical', date: '2015', tags: ['classical'],
      by: 'By Johann Sebastian Bach, from Book 1. Played by Kimiko Ishizaka, piano.',
      page: 'https://kimikoishizaka.bandcamp.com/album/bach-well-tempered-clavier-book-1',
      tracks: [['prelude-no-2', 8], ['prelude-no-3', 18], ['prelude-no-5', 2], ['prelude-no-11', 9], ['prelude-no-14', 5], ['prelude-no-15', 19], ['prelude-no-23', 15]] },
  ];

  // ── the covers: a pattern in one colour on another ──
  const COLOURS = [['#3b2f6b', '#e0a860'], ['#14423a', '#8fcfbd'], ['#5c1f2b', '#f2b880'], ['#123a5e', '#7fc4e8'], ['#6b4a12', '#f4dc8a'],
    ['#4a1f5c', '#e59ad0'], ['#1f4d1f', '#c4dc7a'], ['#702a12', '#ff9d6b'], ['#22262e', '#b9c2cf'], ['#0f4a5a', '#f2d9b0']];
  // for each album its pattern and its colours, no two the same, and chosen so that neighbours on the wall differ
  const COVERS = ('29 52 40 08 61 13 37 44 66 59 12 35 28 01 53 17 20 64 09 32 46 68 55 31 47 23 14 00 42 26 '
    + '19 05 38 51 67 04 43 30 56 62 25 18 39 07 41 24 50 63 06 15 58 69 02 11 27 34 60 16 45 33').split(' ').map(two => [...two].map(Number));

  const each = (n, draw) => Array.from({ length: n }, (_, i) => draw(i)).join('');
  const PATTERNS = [
    /* a disc */ n => `<circle cx="${38 + n * 7 % 25}" cy="${42 + n * 5 % 18}" r="30"/>`,
    /* rings */ () => each(5, i => `<circle cx="50" cy="50" r="${10 + 14 * i}" fill="none" stroke="currentColor" stroke-width="6"/>`),
    /* slanting bands */ () => each(6, i => `<path d="M${10 + 34 * i} 0h16l-200 200h-16z"/>`),
    /* bars from the left */ n => each(6, i => `<path d="M0 ${8 + 16 * i}h${30 + (i * 29 + n * 17) % 70}v8H0z"/>`),
    /* a quarter of a ring */ () => '<circle cx="100" cy="100" r="75" fill="none" stroke="currentColor" stroke-width="50"/>',
    /* waves */ n => each(5, i => `<path fill="none" stroke="currentColor" stroke-width="7" d="M${Array.from({ length: 53 }, (_, k) => 2 * k - 2)
      .map(x => `${x} ${(12 + 19 * i + 9 * Math.sin(x / 12 + n)).toFixed(1)}`).join('L')}"/>`),
    /* dots */ n => each(16, i => `<circle cx="${12.5 + 25 * (i % 4)}" cy="${12.5 + 25 * (i >> 2)}" r="${3 + ((i % 4) + (i >> 2) + n) % 4 * 2.4}"/>`),
  ];
  function coverOf(n) {
    const [pattern, colours] = COVERS[n], [ground, drawn] = COLOURS[colours];
    return `<svg xmlns="http://www.w3.org/2000/svg" width="800" height="800" viewBox="0 0 100 100"><path fill="${ground}" d="M0 0h100v100H0z"/>`
      + `<g fill="${drawn}" color="${drawn}">${PATTERNS[pattern](n)}</g></svg>`;
  }

  const ALBUMS = COVERS.map(([, colours], n) => {
    const its = REAL[n % REAL.length], time = Math.floor(n / REAL.length) + 1;
    return {
      title: time === 1 ? its.title : `${its.title} (${time})`, artist: its.artist, genre: its.genre, date: its.date, tags: its.tags,
      format: 'AAC', added: 3 * n + 1, cover: coverOf(n), color: COLOURS[colours][1],
      tracks: its.tracks.map(([piece]) => [PIECES[piece].title, PIECES[piece].seconds, 0, PIECES[piece]]),
      about: `${its.by}\n${time === 1 ? 'Other albums of this demo are the same one again, with a number after the name.'
        : `This is the album “${its.title}” again: the demo has three real ones, many times each, so that there is something to scroll.`}`,
      source: 'The recordings belong to their artists, who have nothing to do with Wax Player. They were made into smaller files; nothing was cut. The cover was drawn for this demo.',
      links: [{ type: 'The artist’s page', url: its.page }, LICENCE, { type: 'All credits', url: CREDITS }],
    };
  });

  /** "Demo mix": each piece once, the short ones first. As places: [number of the album from 0, of the track from 0]. */
  const MIX = REAL.flatMap((a, r) => a.tracks.map(([piece, time], t) => ({ at: [r + REAL.length * (time - 1), t], seconds: PIECES[piece].seconds })))
    .sort((x, y) => x.seconds - y.seconds).map(p => p.at);

  const api = { ALBUMS, MIX };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.WaxDemoAlbums = api;
})(typeof self !== 'undefined' ? self : this);
