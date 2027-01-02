// ─────────────────────────────────────────────────────────────────
//  DECADES: the first row of the Library's Playlists tab. A tile for each decade of the library: a click plays it, shuffled, and its playlist is made
//  then if it was not (server-kotlin/shared/decades.md); its name opens it. Only where the server can (`decades` in /api/hello).
//  The playlist's own page is a playlist's (playlists.js), without what would change it.
//  A tile shows a line drawing on a dashed frame until its picture is there: static/decades/<decade>.jpg, square, with its number in PICTURES.
// ─────────────────────────────────────────────────────────────────
const Decades = (() => {
  const PICTURES = [];  // 0 for before 1950, 1950, 1960...: tests/decades.test.js compares it with the folder
  const LINES = {  // 100 by 100; `on`: filled
    0: '<ellipse cx="32" cy="32" rx="9" ry="25" transform="rotate(38 32 32)"/><path d="M47 12C52 30 58 44 68 50M17 52C36 50 50 54 62 58"/><path d="M68 50a6 6 0 0 1-2 14v6"/><rect x="40" y="70" width="48" height="18" rx="3"/>',
    1950: '<path d="M18 88V44a32 32 0 0 1 64 0v44z"/><path d="M31 88V45a19 19 0 0 1 38 0v43"/><circle cx="50" cy="45" r="8"/><path d="M31 64h38M42 76h16"/>',
    1960: '<rect x="12" y="34" width="76" height="48" rx="8"/><path d="M28 34V22h44v12"/><circle cx="34" cy="58" r="13"/><path d="M58 48h20M58 58h20"/><circle class="on" cx="74" cy="70" r="3.5"/>',
    1970: '<circle cx="45" cy="54" r="35"/><circle class="on" cx="45" cy="54" r="11"/><path d="M45 30a24 24 0 0 0-24 24M45 78a24 24 0 0 0 24-24"/><path d="M90 12v26L74 54"/>',
    1980: '<rect x="10" y="24" width="80" height="54" rx="7"/><rect x="26" y="36" width="48" height="18" rx="9"/><circle class="on" cx="36" cy="45" r="3"/><circle class="on" cx="64" cy="45" r="3"/><path d="M28 78l6-13h32l6 13"/>',
    1990: '<circle cx="50" cy="50" r="38"/><circle cx="50" cy="50" r="9"/><path d="M50 22a28 28 0 0 1 28 28M50 32a18 18 0 0 1 18 18"/><path d="M50 78a28 28 0 0 1-28-28M50 68a18 18 0 0 1-18-18"/>',
    2000: '<rect x="34" y="42" width="32" height="48" rx="7"/><rect x="42" y="50" width="16" height="12" rx="2"/><path d="M43 72h14M43 80h14"/><path d="M50 42c0-14-28-4-28-18M50 42c0-14 28-4 28-18"/><circle class="on" cx="22" cy="17" r="6.5"/><circle class="on" cx="78" cy="17" r="6.5"/>',
    2010: '<path d="M18 62V50a32 32 0 0 1 64 0v12"/><rect x="10" y="56" width="17" height="28" rx="7"/><rect x="73" y="56" width="17" height="28" rx="7"/>',
    2020: '<rect x="30" y="38" width="40" height="50" rx="16"/><circle cx="50" cy="68" r="8"/><path d="M39 27a16 16 0 0 1 22 0M30 17a29 29 0 0 1 40 0"/>',
  };
  let list = [];      // GET /api/decades; empty: none, or a server without them
  let started = null; // { decade, zone }: what was started here. A queue does not say which playlist it came from
  let person = 0;

  const nameOf = of => (of ? say('stats.decade', { year: String(of) }) : say('decades.early'));
  const _words = (key, of) => (of ? say(`decades.${key}`, { year: String(of) }) : say(`decades.${key}_early`));
  const _year = id => albums.find(a => a.id === id)?.year || 0;
  const _has = (of, year) => year > 0 && (of ? year >= of && year < of + 10 : year < 1950);

  /** That decade was started here, and a track of it is on. */
  const on = of => !!started && started.decade === of && started.zone === playerState?.zone && _has(of, _year(playerState.track?.album_id));
  const _plays = of => on(of) && !!playerState.playing;

  const pictureHtml = of => (PICTURES.includes(of) ? `<img class="dec-picture" src="static/decades/${of}.jpg" alt="" loading="lazy">`
    : `<span class="dec-lines"><svg viewBox="0 0 100 100" aria-hidden="true">${LINES[of] || LINES[2020]}</svg></span>`);

  /** Asks anew; the tab is drawn again when something is another. */
  async function load() {
    const mine = person;
    let got = [];
    try {
      if (await Hello.can('decades')) got = (await apiGet('/api/decades')).decades;
    } catch (e) { got = list; }
    if (mine !== person || JSON.stringify(got) === JSON.stringify(list)) return;
    list = got;
    Playlists.decadesCame();
  }

  function _tileHtml(d) {
    const of = d.decade, count = d.tracks ? say('count.tracks', { n: d.tracks }) : say('decades.none');
    return `<div class="dec-card" data-decade="${of}" data-playlist="${esc(d.playlist)}" data-on-click="Playlists.open(this.dataset.playlist)">
      <div class="dec-tile"${d.tracks ? ` data-on-click="event.stopPropagation(); Decades.play(${of})"` : ''}>${pictureHtml(of)}
        ${d.tracks ? `<button type="button" class="dec-play"><i class="bi" aria-hidden="true"></i></button>` : ''}</div>
      <h4 ${rowKey(`${nameOf(of)}, ${count}`)} class="dec-name font-headline">${esc(nameOf(of))}</h4>
      <p class="text-sm text-on-surface-v">${esc(count)}</p></div>`;
  }

  /** The row with its heading, those that the search finds; '' when there is none. */
  function html(q) {
    const some = list.filter(d => !q || foldText(nameOf(d.decade)).includes(q));
    return some.length ? `<h3 class="dec-head">${esc(say('decades.decades'))}</h3><div class="dec-row" data-rows="grid">${some.map(_tileHtml).join('')}</div>` : '';
  }

  /** What plays is marked, and its tile pauses it. */
  function mark() {
    document.querySelectorAll('.dec-card').forEach(card => {
      const of = Number(card.dataset.decade), button = card.querySelector('.dec-play'), name = card.querySelector('.dec-name'), plays = _plays(of);
      card.classList.toggle('current', on(of));
      if (on(of)) name.setAttribute('aria-current', 'true');
      else name.removeAttribute('aria-current');
      if (!button) return;
      const says = _words(plays ? 'pause' : 'play', of), icon = `bi ${plays ? 'bi-pause-fill' : 'bi-play-fill'}`;
      if (button.getAttribute('aria-label') !== says) button.setAttribute('aria-label', button.title = says);
      if (button.firstElementChild.className !== icon) button.firstElementChild.className = icon;
    });
  }

  /** The tile: plays it, shuffled; once it is on, pauses it and goes on. */
  async function play(of) {
    const d = list.find(x => x.decade === of);
    if (!d) return;
    if (on(of)) return togglePlay();
    await begin(d.playlist, of, { shuffle: true });
  }

  /** Plays the playlist of a decade, and says so once it does. */
  async function begin(playlist, of, how) {
    const was = playerState?.queue_version, zone = WaxZone.get(), mine = person;
    await playerCommand('play', { playlist, ...how });
    if (mine !== person || zone !== WaxZone.get() || !playerState || playerState.queue_version === was) return;  // it did not start: that was said
    started = { decade: of, zone: playerState.zone };
    mark();
    if (how.shuffle) toast(_words('plays', of));
    load();  // its playlist is made now
  }

  function otherPerson() {
    person++;
    list = [];
    load();
  }

  return { load, html, mark, play, begin, on, nameOf, pictureHtml, otherPerson, pictures: PICTURES, lines: LINES, any: () => list.length > 0,
    playlistName: id => { const d = list.find(x => x.playlist === id); return d ? nameOf(d.decade) : ''; } };
})();

Acts.of('Decades', Decades, 'play');
