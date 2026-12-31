// ─────────────────────────────────────────────────────────────────
//  DISCS: an album of many discs (its page, album.js). A bar above the tracks says the disc shown, and opens the list of all; it
//  stays at the top while the tracks pass. "All" shows every track in one list: then the bar says the disc one is in.
//  Fewer discs than FROM are one list, as ever. What is shown first is the same in every client (shared/cases/album.json).
// ─────────────────────────────────────────────────────────────────

const Discs = (() => {
  const FROM = 4;  // discs: fewer are a short scroll away
  const KEY = 'wp.discs';  // album id -> the disc last chosen on this device
  const KEPT = 200;  // albums
  const $ = id => document.getElementById(id);
  let shown = null;  // { album: its id, disc, all, held }

  const numbers = album => [...new Set((album.tracks || []).map(t => t.disc_no || 0))];
  const many = album => numbers(album).length >= FROM;
  const tracksOf = (album, n) => album.tracks.filter(t => (t.disc_no || 0) === n);
  const discOf = (album, id) => {
    const t = album.tracks.find(x => x.id === id);
    return t ? t.disc_no || 0 : null;
  };

  /** The disc an album opens with: of the track it was opened for (found in a search), else of the one that plays, else the one chosen
   *  last on this device, else the first. */
  function first(album, { track = null, playing = null, chosen = null } = {}) {
    const all = numbers(album);
    return [discOf(album, track), discOf(album, playing), chosen].find(n => n !== null && all.includes(n)) ?? all[0];
  }

  // ── the disc last chosen ──

  function _kept() {
    try {
      const v = JSON.parse(localStorage.getItem(KEY));
      return Array.isArray(v) ? v.filter(Array.isArray) : [];
    } catch (e) {
      return [];
    }
  }

  function _keep(id, n) {
    try {
      localStorage.setItem(KEY, JSON.stringify([[id, n], ..._kept().filter(([a]) => a !== id)].slice(0, KEPT)));
    } catch (e) { /* no room: it opens with the first disc */ }
  }

  // ── what is written ──

  const _own = (album, n) => _discTitle(tracksOf(album, n)[0]?.disc_title, album.title);
  const _title = (album, n) => [`Disc ${n || '?'}`, _own(album, n)].filter(Boolean).join(' · ');
  const _count = tracks => `${tracks.length} track${tracks.length === 1 ? '' : 's'}`;
  const _ids = n => tracksOf(_currentAlbum, n).map(t => t.id);
  const _playing = () => (typeof playerState === 'undefined' ? null : playerState?.track?.id ?? null);  // the component lab has no player

  function _pickLabel(album, n) {
    const last = Math.max(...numbers(album));
    return [`Disc ${n || '?'}${last > 0 ? ` of ${last}` : ''}`, _own(album, n), 'choose a disc'].filter(Boolean).join(', ');
  }

  function _tracksHtml(album) {
    const list = `<div data-rows class="tracklist py-1">${_tracklistHtml(album, shown.all ? null : shown.disc)}</div>`;
    if (shown.all) return list;
    const mine = tracksOf(album, shown.disc), name = `disc ${shown.disc || '?'}`;
    return `<div class="disc-line">
        <span class="flex-1 min-w-0">${_count(mine)} · ${fmtLength(mine.reduce((s, t) => s + (t.duration || 0), 0))}</span>
        <button class="track-action" data-on-click="Discs.play()" title="Play this disc" aria-label="Play ${name}"><i class="bi bi-play-fill"></i></button>
        <button class="track-action" data-on-click="Discs.more(this)" title="More" aria-label="More for ${name}" aria-haspopup="menu" aria-expanded="false"><i class="bi bi-three-dots-vertical"></i></button>
      </div>${list}`;
  }

  /** The tracks of an album's page. An album drawn again stays on the disc it showed. `track`: the one it was opened for. */
  function html(album, track = null) {
    if (!many(album)) {
      shown = null;
      return `<div data-rows class="tracklist bg-surface-low rounded-lg py-1">${_tracklistHtml(album)}</div>`;
    }
    if (shown?.album !== album.id || track || !numbers(album).includes(shown.disc)) {
      const chosen = _kept().find(([id]) => id === album.id)?.[1] ?? null;
      shown = { album: album.id, disc: first(album, { track, playing: _playing(), chosen }), all: false, held: null };
    }
    const n = shown.disc;
    return `<div id="disc-list">
        <div id="disc-bar" class="disc-bar bg-bg/80 backdrop-blur-xl">
          <div class="disc-pick-room"><button id="disc-pick" type="button" class="disc-pick" data-on-click="Discs.pick(this)" aria-haspopup="menu" aria-expanded="false"
            aria-label="${esc(_pickLabel(album, n))}"><span>${esc(_title(album, n))}</span><i aria-hidden="true" class="bi bi-chevron-down"></i></button></div>
          <button id="disc-all" type="button" class="disc-all" data-on-click="Discs.toggleAll()" aria-pressed="${shown.all}" aria-label="All discs" title="All discs in one list"><span>All</span></button>
        </div>
        <p id="disc-say" class="sr-only" aria-live="polite"></p>
        <div id="disc-tracks" class="bg-surface-low rounded-lg">${_tracksHtml(album)}</div>
      </div>`;
  }

  // ── the page ──

  const _here = () => (shown && _currentAlbum?.id === shown.album && $('disc-list') ? _currentAlbum : null);

  function _say(n) {
    const album = _here(), pick = $('disc-pick');
    shown.disc = n;
    pick.firstElementChild.textContent = _title(album, n);
    pick.setAttribute('aria-label', _pickLabel(album, n));
  }

  function _draw() {
    const album = _here();
    $('disc-all').setAttribute('aria-pressed', String(shown.all));
    $('disc-tracks').innerHTML = _tracksHtml(album);
    if (typeof _markCurrentTrack === 'function') _markCurrentTrack();
  }

  /** Scrolls so that `el` begins right under the bar; `up`: only back to it, when the page is past it. */
  function _under(el, up = false) {
    const list = $('disc-list'), bar = $('disc-bar');
    const top = parseFloat(getComputedStyle(bar).top) || 0;  // where the bar stops
    const by = el === list ? list.getBoundingClientRect().top - top : el.getBoundingClientRect().top - top - bar.offsetHeight;
    if (!up || by < 0) window.scrollBy({ top: by, behavior: 'instant' });
  }

  function _toDisc(n) {
    const album = _here();
    if (n === numbers(album)[0]) _under($('disc-list'), true);
    else _under($('disc-tracks').querySelector(`.disc-heading[data-disc="${n}"]`));
    shown.held = { n, y: window.scrollY };  // the last disc may be too short to come up to the bar: it is the one asked for all the same
  }

  function choose(n) {
    const album = _here();
    if (!album || !numbers(album).includes(n)) return;
    _keep(album.id, n);
    _say(n);
    if (shown.all) _toDisc(n);
    else {
      _draw();
      _under($('disc-list'), true);
    }
    $('disc-say').textContent = `${_title(album, n).replace(' · ', ', ')}, ${_count(tracksOf(album, n))}`;
  }

  /** One disc or all: the disc in the bar stays in view, both ways. */
  function toggleAll() {
    if (!_here()) return;
    shown.all = !shown.all;
    shown.held = null;
    _draw();
    if (shown.all) _toDisc(shown.disc);
    else _under($('disc-list'), true);
  }

  function pick(el) {
    if (!_here()) return;
    PopMenu.toggle(el, 'discs', () => {
      const album = _here(), playing = discOf(album, _playing());
      return numbers(album).map(n => ({
        name: _own(album, n) || `Disc ${n || '?'}`,
        on: n === shown.disc,
        last: true,
        number: n,
        mark: n === playing ? '<i class="bi bi-volume-up-fill pop-number" role="img" aria-label="Playing"></i>' : `<span class="pop-number">${n || '?'}</span>`,
        says: _count(tracksOf(album, n)),
        run: () => choose(n),
      }));
    }, { list: true });
  }

  const play = () => { if (_here()) playerCommand('play', { track_ids: _ids(shown.disc) }); };

  function more(el) {
    const ids = _ids(shown.disc);
    PopMenu.toggle(el, 'disc', () => [
      { name: 'Play next', icon: 'bi-arrow-return-right', run: () => queueTracks(ids, 'next') },
      { name: 'Add to queue', icon: 'bi-plus-lg', run: () => queueTracks(ids, 'end') },
    ]);
  }

  /** The album opened for one of its tracks: that track in view. */
  function showTrack(id) {
    const album = _here(), its = album && discOf(album, Number(id));
    if (its && !shown.all && its !== shown.disc) choose(its);
    if (album) $('disc-tracks').querySelector(`.track-row[data-track-id="${Number(id)}"]`)?.scrollIntoView({ block: 'center', behavior: 'instant' });
  }

  // "All": the bar says the disc one is in
  let waits = false;
  function _passed() {
    waits = false;
    if (!shown?.all || !_here()?.tracks || !$('disc-list').offsetParent) return;
    if (shown.held && Math.abs(window.scrollY - shown.held.y) < 2) return;
    shown.held = null;
    const under = $('disc-bar').getBoundingClientRect().bottom + 1;
    const heads = [...$('disc-tracks').querySelectorAll('.disc-heading')];
    const at = heads.filter(h => h.getBoundingClientRect().top <= under).pop() || heads[0];
    const n = Number(at.dataset.disc);
    if (n !== shown.disc) _say(n);
  }
  window.addEventListener('scroll', () => {
    if (waits || !shown?.all) return;
    waits = true;
    requestAnimationFrame(_passed);
  }, { passive: true });

  // where the bar stops: under the top bar, whose height goes with the size of the text
  const _top = () => document.querySelector('body > header');
  if (typeof ResizeObserver !== 'undefined' && _top()) {
    new ResizeObserver(() => document.documentElement.style.setProperty('--top-bar', `${_top().offsetHeight}px`)).observe(_top());
  }

  /** Another album opens: what was shown is forgotten. */
  const leave = () => { shown = null; };

  return { FROM, many, first, html, choose, toggleAll, pick, play, more, showTrack, leave };
})();

Acts.of('Discs', Discs, 'more pick play toggleAll');
