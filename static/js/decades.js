// ─────────────────────────────────────────────────────────────────
//  DECADES: the first row of the Library's Playlists tab. A tile for each decade of the library: a click plays it, shuffled, and its playlist is made
//  then if it was not (server-kotlin/shared/decades.md); its name opens it. Only where the server can (`decades` in /api/hello).
//  The playlist's own page is a playlist's (playlists.js), without what would change it.
//  A tile shows "90s" in a dashed frame until its picture is there: static/decades/<decade>.jpg, square, with its number in PICTURES.
// ─────────────────────────────────────────────────────────────────
const Decades = (() => {
  const PICTURES = [];  // 0 for before 1950, 1950, 1960...: tests/decades.test.js compares it with the folder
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
    : `<span class="dec-word font-headline${of ? '' : ' dec-long'}" aria-hidden="true">${esc(of ? say('decades.short', { year: String(of).slice(2) }) : '< 1950')}</span>`);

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

  return { load, html, mark, play, begin, on, nameOf, pictureHtml, otherPerson, pictures: PICTURES, any: () => list.length > 0,
    playlistName: id => { const d = list.find(x => x.playlist === id); return d ? nameOf(d.decade) : ''; } };
})();

Acts.of('Decades', Decades, 'play');
