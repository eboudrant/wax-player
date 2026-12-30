// The demo site's albums: sixty, all invented, with their artists, tracks and covers. No music belongs to them.
// Loaded with require() in Node and importScripts() in the service worker (as self.WaxDemoAlbums).
(function (root) {
  // artist, genre, then the albums: title, year, how many tracks
  const ARTISTS = [
    ['Tamsin Orrick', 'Folk', ['The Salt Ledger', 2009, 10], ['Wren in the Chimney', 2013, 11], ['Eleven Gates', 2019, 9]],
    ['Plovermoss', 'Ambient', ['Fog Signals for Beginners', 2011, 7], ['Peat Ledger Hours', 2014, 6], ['Slow Lichen', 2018, 8], ['A Map of Puddles', 2023, 7]],
    ['The Brass Umbrellas', 'Jazz', ['Table for Nine and a Goose', 1996, 8], ['Rain on Purpose', 1999, 9], ['Brolly Forecast at Noon', 2004, 8]],
    ['Ingmar Tolk Quintet', 'Jazz', ['Seven Staircases', 1974, 6], ['The Tram to Nowhere', 1977, 7]],
    ['Dovetail Semaphore', 'Electronic', ['Soft Machinery Room', 2016, 10], ['Button Mountain', 2018, 11], ['Night Shift at the Lighthouse', 2021, 9], ['Second Elevator', 2024, 10]],
    ['Odile Varnhem', 'Classical', ['Twelve Small Windows', 2006, 12], ['Études for a Cold Piano', 2012, 10], ['Winter Inventory', 2020, 9]],
    ['Copperwick', 'Rock', ['Gravel Season', 1987, 10], ['Every Other Bridge', 1991, 11], ['Loud Carpentry', 1994, 10], ['The Long Garage', 2002, 12]],
    ['Juniper Ashdown', 'Soul', ['Sunday Has a Porch', 1972, 9], ['Kettle Blues', 1975, 9], ['Honey on the Ledger', 1979, 10]],
    ['Tin Aquarium', 'Pop', ['Paper Submarine Club', 2005, 11], ['Fourteen Goldfish', 2008, 12], ['Glass Bottom Summer', 2015, 10]],
    ['Mostly Harbours', 'Indie', ['Ferry Timetable', 2010, 10], ['Forty Lost Mittens Office', 2014, 11], ['We Moved the Piano', 2017, 10], ['Small Tides', 2022, 9]],
    ['Quillon & Bramble', 'Folk', ['Hedge School', 2001, 10], ['The Borrowed Fiddle', 2007, 11]],
    ['Velda Marrow', 'Electronic', ['Pylon Garden', 2012, 9], ['Low Voltage Choir', 2015, 8], ['Static for Two', 2020, 10]],
    ['The Unreturned Atlases', 'Indie', ['Hush Trolley', 2003, 11], ['Stamped and Returned', 2006, 10], ['Lamp for the Third Shelf', 2011, 10]],
    ['Baltasar Finch', 'Classical', ['Suite for an Empty Station', 1998, 7], ['Nocturnes in Brown', 2003, 8]],
    ['Mangrove Telegraph', 'Dub', ['Wet Copper', 1981, 8], ['Bassline Causeway', 1984, 8], ['Estuary Version', 1988, 9]],
    ['Hollis Wetherby', 'Country', ['Fence Posts for Marguerite', 1969, 10], ['A Truck Named Patience', 1973, 11], ['Half a Mile of Rain', 1980, 10]],
    ['Neon Turnip', 'House', ['Vegetable Disco', 2013, 8], ['Compost After Midnight', 2016, 9], ['Turnips in the Stairwell', 2022, 8]],
    ['Sable Kitewood', 'Hip hop', ['Corner Shop Almanac', 1997, 13], ['Kites Over Block Nine', 2001, 14], ['Receipts for the Moon Bus', 2010, 12]],
    ['Orchard Static', 'Shoegaze', ['Blurred Pears', 1992, 9], ['The Hum Between Trees', 1995, 8], ['Windfall Arithmetic', 2018, 9]],
    ['Lumi Harkoven', 'Pop', ['Snow Globe Repair', 2017, 10], ['Mittens in July', 2021, 11]],
  ];
  // the names of the tracks: one word of each, never the same two twice
  const FIRST = ['Amber', 'Borrowed', 'Crooked', 'Distant', 'Early', 'Folded', 'Green', 'Hollow', 'Idle', 'Jagged', 'Kindly', 'Lost', 'Mended', 'Narrow', 'Open', 'Painted', 'Quiet',
    'Rusted', 'Silver', 'Tangled', 'Uneven', 'Velvet', 'Wandering', 'Yellow', 'Backwards', 'Midweek', 'Northbound', 'Sleepless', 'Wooden', 'Tidy'];
  const SECOND = ['Almanac', 'Barometer', 'Causeway', 'Doorbell', 'Envelope', 'Fountain', 'Gateway', 'Harvest', 'Inkwell', 'Junction', 'Kettle', 'Lantern', 'Meadow', 'Notebook',
    'Orchard', 'Pavement', 'Quarry', 'Rooftop', 'Staircase', 'Teacup', 'Umbrella', 'Viaduct', 'Windmill', 'Yardstick', 'Compass', 'Marmalade', 'Signpost', 'Thimble', 'Weathervane', 'Zipper', 'Mitten'];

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

  // round by round an album of each artist, so that neighbours on the wall differ
  const LIST = [];
  for (let round = 0; LIST.length < COVERS.length; round++) for (const [artist, genre, ...albums] of ARTISTS) if (albums[round]) LIST.push([artist, genre, ...albums[round]]);

  let n = 0;
  const ALBUMS = LIST.map(([artist, genre, title, year, count], i) => ({
    title, artist, genre, date: String(year), tags: [genre.toLowerCase()], added: 3 * i + 1, cover: coverOf(i), color: COLOURS[COVERS[i][1]][1],
    tracks: Array.from({ length: count }, () => {
      const k = n++ * 7 % (FIRST.length * SECOND.length);
      return [`${FIRST[k % FIRST.length]} ${SECOND[k % SECOND.length]}`, 118 + k * 53 % 241, 0];
    }),
    about: `An album that does not exist, by ${artist}, who does not either: everything in this demo is invented. On your own Wax Player, a short text about the album stands here.`,
    source: 'Invented for this demo, the cover too.',
    links: [],
  }));

  const api = { ALBUMS };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.WaxDemoAlbums = api;
})(typeof self !== 'undefined' ? self : this);
