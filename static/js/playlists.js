// ─────────────────────────────────────────────────────────────────
//  PLAYLISTS (server/playlists.py): each person's own. The Library's Playlists tab and its place for deleted ones, a playlist's page
//  (#playlist/<id>), "Add to a playlist" for a track or an album, "Save as a playlist" in Up next.
//  A change says what is done to which line (its `item`, not its place) and is shown at once. When the server's answer is not the next `rev`,
//  something else has changed the playlist too: it is read again. Changes are sent one after another, and a read that one of them has overtaken
//  is made again.
// ─────────────────────────────────────────────────────────────────
const Playlists = (() => {
  const $ = id => document.getElementById(id);
  const AGAIN_AFTER = 2000;  // ms: the tab drawn again sooner (somebody types in the search) does not ask the server
  const PATIENCE = 20000;    // ms: a change without an answer by then has failed, and the next one gets its turn
  const PART = 300;          // lines drawn at a time: more come while scrolling
  const AT_ONCE = 4000;      // tracks in one request outside, where it may have 64 KB
  const ICON = 'bi-music-note-list';

  let sort = localStorage.getItem('wp.playlistSort') || 'changed';
  let lists = null;     // GET /api/playlists; null: not asked yet
  let askedAt = 0;
  let askedFor = '';    // the place of the last question: the tab, or 'deleted'
  let seq = 0;          // an answer that is late, or about somebody else, is not shown
  let page = null;      // the playlist whose page is open, with its items
  let shown = 0;        // how many of its lines are drawn
  let opened = 0;
  let fromApp = false;  // its page was opened from inside the app: Back goes back in history
  let afresh = false;   // opened anew: from its top, not where it was left
  let more = null;      // the observer of the end of the lines
  let turn = Promise.resolve();  // the changes on their way, one after another
  let waiting = 0;      // how many
  const unsent = [];    // those that wait for the ones before them
  let changes = 0;      // how many there have been
  const flows = new Map();  // a playlist's page -> { waiting, failed, sure } while changes of it are on their way
  let person = 0;       // one more with each change of who listens: an answer for another one says nothing
  let stale = false;    // the server may know something else than this page: read it when nothing is on its way
  let naming = null;    // what to do with the name in the dialog
  let answering = null; // what to do when the question is answered with yes
  let adding = null;    // { what: { track_ids } or { album_id }, name } for the dialog

  const chance = () => Array.from(crypto.getRandomValues(new Uint8Array(16)), b => b.toString(16).padStart(2, '0')).join('');
  const place = id => `#playlist/${id}`;
  /** "5 tracks, 2 episodes": what is in it; '' when nothing is. */
  const inIt = (tracks, episodes = 0) => [tracks > episodes && say('count.tracks', { n: tracks - episodes }), episodes && say('count.episodes', { n: episodes })].filter(Boolean).join(', ');
  const isLost = i => i.id === null && !isEpisode(i);           // a track whose file is gone; an episode is never one of them, as it may come back
  const canPlay = i => i.id !== null && i.can_play !== false;

  /** The server's answer; when it says no, its own words are told. null: nothing was done. `ifGone`: the answer when none of the tracks is in the library any more. */
  async function _post(path, body = {}, headers = waxHeaders({ 'Content-Type': 'application/json' }), who = person, ifGone = null) {
    try {
      const text = JSON.stringify(body);  // finished too when the page is closed meanwhile; a browser does that up to 64 KB
      const r = await fetch(`/api/playlists${path}`, { method: 'POST', headers, body: text, keepalive: text.length < 30000,
        signal: AbortSignal.timeout?.(PATIENCE) });
      const answer = await r.json().catch(() => ({}));
      if (who !== person) return null;
      if (r.ok) return answer;
      if (ifGone && r.status === 404 && answer.error === 'not in the library any more') return ifGone;
      const words = answer.error && r.status !== 404;
      toast(words ? answer.error[0].toUpperCase() + answer.error.slice(1) : failureText({ status: r.status }, say('playlists.gone')), 'error');
    } catch (e) {
      if (who === person) toast(failureText(e), 'error');
    }
    return null;
  }

  /** The same after those that were asked before it, for the person who listens now. */
  async function _inTurn(path, body) {
    const who = person, mine = { path, body, headers: waxHeaders({ 'Content-Type': 'application/json' }) };
    waiting++;
    changes++;
    unsent.push(mine);
    const answer = await (turn = turn.then(() => {
      if (!unsent.includes(mine)) return null;  // the page was closed meanwhile, and is here again: it is read again
      unsent.shift();
      return _post(path, body, mine.headers, who);
    }));
    waiting--;
    setTimeout(_catchUp);  // after whoever asked has seen the answer
    return who === person ? answer : null;
  }

  /** The page is closed or loaded again: what still waits is sent now, all at once: of the moves of one line only the last, as they may arrive in any order. */
  function _sendAll() {
    const all = unsent.splice(0), line = u => u.path.endsWith('/move') && `${u.path} ${u.body.items}`;
    for (const { path, body, headers } of all.filter((u, i) => !line(u) || !all.slice(i + 1).some(v => line(v) === line(u)))) fetch(`/api/playlists${path}`, { method: 'POST', headers, body: JSON.stringify(body), keepalive: true }).catch(() => {});
  }

  // ── the tab ──────────────────────────────────────────────

  function _mosaic(p, cls = '') {
    return `<span class="pl-covers ${cls}">${_mosaicHtml(p.covers.map(art_hash => ({ art_hash })), ICON)}</span>`;
  }

  function _cardHtml(p) {
    return `
      <button class="browse-card group" data-playlist="${esc(p.id)}" data-on-click="Playlists.open(this.dataset.playlist)">
        ${_mosaicHtml(p.covers.map(art_hash => ({ art_hash })), ICON)}
        <h3 class="font-headline font-bold text-sm leading-tight text-on-surface truncate mt-3 w-full">${esc(p.name)}</h3>
        <p class="font-body text-xs text-on-surface-v mt-1">${esc(inIt(p.tracks, p.episodes) || say('playlists.no_tracks_yet'))}</p>
        ${p.tracks ? `<p class="font-label text-3xs text-outline uppercase tracking-widest mt-1">${esc(fmtLength(p.duration))}</p>` : ''}
      </button>`;
  }

  /** The tab, or the place for deleted ones, in the Library's body (browse.js). */
  function draw() {
    const box = $('browse-body');
    if (Date.now() - askedAt > AGAIN_AFTER || askedFor !== browseValue) load();
    if (browseValue === 'deleted') return _drawDeleted(box);
    if (!lists) {
      box.innerHTML = lists === null ? '<div class="text-center py-8"><div class="inline-block w-6 h-6 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></div></div>'
        : `<p class="text-sm text-danger">${esc(say('playlists.not_loaded'))}</p>`;
      return;
    }
    const q = foldText(_filterText()), decades = Decades.html(q);
    const own = lists.playlists.filter(p => p.decade === undefined);  // those of a decade have their tile
    const list = own.filter(p => !q || foldText(p.name).includes(q));
    if (sort === 'name') list.sort((x, y) => _cmp(x.name, y.name));
    const gone = lists.deleted && !q ? `
      <a class="pl-deleted" href="#library/playlists/deleted"><i class="bi bi-trash3"></i><span>${esc(say('playlists.deleted'))}</span>
        <span class="text-outline tabular-nums">${lists.deleted}</span><i class="bi bi-chevron-right text-xs"></i></a>` : '';
    const set = html => {
      Keys.keep(box, () => { box.innerHTML = decades ? `${decades}<h3 class="dec-head">${esc(say('decades.yours'))}</h3>${html}` : html; });
      Decades.mark();
    };
    if (!own.length) {
      if (q && Decades.any()) return set(`<p class="text-sm text-outline">${esc(say('common.nothing_matches'))}</p>${gone}`);
      return set(`<div class="text-center py-16"><i class="bi ${ICON} text-5xl text-outline block mb-5"></i>
        <h4 class="text-on-surface font-medium text-lg">${esc(say('playlists.none'))}</h4>
        <p class="text-sm text-on-surface-v mt-2 mb-6">${esc(say('playlists.none_about'))}</p>
        <button class="btn-primary-new" data-on-click="Playlists.make()">${esc(say('playlists.new'))}</button></div>${gone}`);
    }
    const make = `<button class="browse-card group" data-on-click="Playlists.make()"><span class="pl-new"><i class="bi bi-plus-lg"></i></span>
        <h3 class="font-headline font-bold text-sm leading-tight text-on-surface truncate mt-3">${esc(say('playlists.new'))}</h3></button>`;
    set(!list.length ? `<p class="text-sm text-outline">${esc(say('common.nothing_matches'))}</p>`
      : `<div class="${_CARD_GRID}">${q ? '' : make}${list.map(_cardHtml).join('')}</div>${gone}`);
  }

  const _onTab = () => browseMode === 'playlists' && currentView === 'library';
  const decadesCame = () => { if (_onTab()) draw(); };  // decades.js

  async function load() {
    askedAt = Date.now();
    askedFor = browseValue;
    Decades.load();
    const mine = ++seq;
    const [now, gone] = await Promise.all([
      apiGet('/api/playlists').catch(() => null),
      browseValue === 'deleted' ? apiGet('/api/playlists?deleted=1').catch(() => null) : null,
    ]);
    if (mine !== seq) return;
    const before = JSON.stringify([lists, deleted]);
    lists = now || lists || false;
    if (askedFor === 'deleted') deleted = gone || deleted || false;
    if (!now) askedAt = Date.now();  // after a slow failure too: not at once again
    if (_onTab() && (JSON.stringify([lists, deleted]) !== before)) draw();
  }

  /** Something was changed here: the tab is read again when it is looked at next, now if it is. */
  function _changed() {
    askedAt = 0;
    if (_onTab()) load();
  }

  // ── deleted ones ─────────────────────────────────────────

  let deleted = null;  // GET /api/playlists?deleted=1

  function _drawDeleted(box) {
    const q = foldText(_filterText()), list = (deleted?.playlists || []).filter(p => !q || foldText(p.name).includes(q));
    const row = p => `
      <div class="pl-pick" data-playlist="${esc(p.id)}">
        ${_mosaic(p)}
        <span class="min-w-0 flex-1"><span class="block text-sm text-on-surface truncate">${esc(p.name)}</span>
          <span class="block text-xs text-on-surface-v">${esc(inIt(p.tracks, p.episodes) || say('playlists.no_tracks'))} · ${esc(say('playlists.days_left', { n: p.days_left }))}</span></span>
        <span class="flex flex-wrap justify-end gap-2">
          <button class="btn-ghost-new" data-id="${esc(p.id)}" data-on-click="Playlists.bringBack(this.dataset.id)">${esc(say('playlists.bring_back'))}</button>
          <button class="btn-ghost-new" data-id="${esc(p.id)}" data-on-click="Playlists.purge(this.dataset.id)">${esc(say('playlists.purge'))}</button></span>
      </div>`;
    box.innerHTML = `${_browseHeaderHtml([[say('playlists.playlists'), browseHash('playlists', '')]], say('playlists.deleted'), '')}
      <p class="text-sm text-on-surface-v -mt-4 mb-5">${esc(say('playlists.deleted_about'))}</p>
      ${deleted === null ? '' : !deleted ? `<p class="text-sm text-danger">${esc(say('playlists.not_loaded'))}</p>`
        : list.length ? `<div class="bg-surface-low rounded-lg p-2 max-w-3xl">${list.map(row).join('')}</div>` : `<p class="text-sm text-outline">${esc(say(q ? 'common.nothing_matches' : 'playlists.deleted_none'))}</p>`}`;
  }

  async function bringBack(id) {
    const p = await _inTurn(`/${id}/restore`);
    if (!p) return _changed();
    _told(say('playlists.is_back', { name: p.name }), say('common.open'), () => open(id));
    _changed();
  }

  function purge(id) {
    const p = deleted?.playlists.find(x => x.id === id);
    if (!p) return;
    _ask(say('playlists.ask_purge', { name: p.name }), say('playlists.ask_purge_about'), say('playlists.purge'), async () => {
      if (await _inTurn(`/${id}/purge`)) toast(say('playlists.is_gone', { name: p.name }));
      _changed();
    });
  }

  // ── its page ─────────────────────────────────────────────

  function open(id) {
    if (location.hash === place(id)) return;
    fromApp = afresh = true;
    location.hash = place(id);  // routeFromHash calls show()
  }

  function close() {
    if (fromApp) {
      fromApp = false;
      history.back();
    } else location.hash = '#library/playlists';
  }

  async function show(id) {
    if (location.hash !== place(id)) history.replaceState(null, '', place(id));  // startup may have set #library
    const same = page?.id === id, from = currentView;
    stale = false;
    if (!same) {
      page = null;
      shown = 0;
      $('playlist-body').innerHTML = '';
    }
    navigateTo('playlist');
    if (!same || afresh) window.scrollTo(0, 0);
    else if (from !== 'playlist') window.scrollTo(0, _viewScroll.playlist || 0);  // else Now Playing was over it: it is where it was
    afresh = false;
    if (await _read(id, same)) Keys.goTo($('playlist-body').querySelector('.album-back'));
  }

  /** The playlist from the server. `quiet`: a page that is there stays when it cannot be had. null: something else came between. */
  async function _read(id, quiet = false) {
    const mine = ++opened, at = changes;
    let p;
    try {
      p = await apiGet(`/api/playlists/${encodeURIComponent(id)}`);
    } catch (e) {
      if (mine !== opened || currentView !== 'playlist') return null;
      if (quiet && e.status !== 404) return false;
      toast(failureText(e, say('playlists.page_gone')), 'error');
      page = null;
      location.hash = '#library/playlists';
      return false;
    }
    if (mine !== opened || currentView !== 'playlist') return null;
    if (page && (drag?.on() || waiting || at !== changes)) {  // it was read before a change was made here
      stale = true;
      _catchUp();
      return null;
    }
    if (quiet && page?.id === id && JSON.stringify(p) === JSON.stringify(page)) return true;
    page = p;
    _drawPage();
    return true;
  }

  /** Reads the open playlist again when something was amiss and nothing is on its way. Cannot it be had, the next change tries again. */
  async function _catchUp() {
    if (!stale || waiting || drag?.on() || !page || currentView !== 'playlist') return;
    stale = false;
    if (await _read(page.id, true) === false) stale = true;
  }

  /** This playlist was changed from somewhere else in the app. */
  function _touched(id) {
    if (page?.id !== id) return;
    stale = true;
    _catchUp();
  }

  function _drawPage() {
    const body = $('playlist-body'), at = body.contains(document.activeElement) ? document.activeElement : null;
    const line = at?.closest('.pl-line')?.dataset.entry, label = at && (at.getAttribute('aria-label') || at.title), seen = at?.matches(':focus-visible');
    const p = page, y = window.scrollY, here = p.items.some(canPlay), decade = p.decade !== undefined;  // one of a decade follows the library: nothing here changes it
    const play = (main, how, icon, name, about) => `<button class="${main ? 'btn-primary-new' : 'btn-ghost-new'} btn-compact" data-on-click="Playlists.play(${how})"${about ? ` title="${esc(about)}"` : ''} aria-label="${esc(name)}"><i class="bi ${icon}"></i><span>${esc(name)}</span></button>`;
    const inOrder = play(!decade, '', `bi-play-fill${decade ? '' : ' text-lg'}`, say('queue.play')), shuffled = play(decade, '{ shuffle: true }', 'bi-shuffle', say('queue.shuffle'), say('queue.shuffle_about'));
    $('playlist-body').innerHTML = `
      <div class="mb-6"><button class="album-back" data-on-click="Playlists.close()" title="${esc(say('common.back_esc'))}"><i class="bi bi-arrow-left text-lg"></i> ${esc(say('common.back'))}</button></div>
      <div class="album-top">
        <div class="album-top-cover"><div class="album-cover pl-cover${decade ? ' dec-tile' : ''}">${decade ? Decades.pictureHtml(p.decade) : _mosaicHtml(p.covers.map(art_hash => ({ art_hash })), ICON)}</div></div>
        <div class="min-w-0 space-y-5">
          <div>
            <p class="font-label text-2xs uppercase tracking-[0.15em] font-bold text-primary mb-2">${esc(say(decade ? 'decades.decade' : 'playlists.playlist'))}</p>
            <h3 class="font-headline font-bold text-3xl @xl:text-4xl @5xl:text-5xl text-on-surface tracking-tight leading-tight line-clamp-3 break-words" id="playlist-title" data-page-name>${esc(decade ? Decades.nameOf(p.decade) : p.name)}</h3>
          </div>
          <div id="playlist-facts" class="flex flex-wrap gap-1.5"></div>
          <div class="flex flex-wrap items-center gap-2">
            ${here ? `${decade ? shuffled + inOrder : inOrder + shuffled}
            <button class="btn-ghost-new btn-compact" data-on-click="Playlists.queue()" title="${esc(say('queue.add_about'))}" aria-label="${esc(say('queue.add'))}"><i class="bi bi-plus-lg"></i><span>${esc(say('queue.add'))}</span></button>` : ''}
            ${decade ? '' : `<button class="btn-ghost-new btn-compact" data-on-click="Playlists.rename()" title="${esc(say('common.rename'))}" aria-label="${esc(say('common.rename'))}"><i class="bi bi-pencil"></i><span>${esc(say('common.rename'))}</span></button>
            <button class="btn-ghost-new btn-compact" data-on-click="Playlists.remove()" title="${esc(say('common.delete'))}" aria-label="${esc(say('common.delete'))}"><i class="bi bi-trash3"></i><span>${esc(say('common.delete'))}</span></button>`}
          </div>
        </div>
      </div>
      ${decade ? `<p class="mt-8 text-sm text-on-surface-v">${esc(p.decade ? say('decades.follows', { year: String(p.decade) }) : say('decades.follows_early'))}</p>` : ''}
      <div id="playlist-lines" class="${decade ? 'mt-3' : 'mt-10'}"></div>`;
    _drawLines();
    window.scrollTo(0, y);
    if (!at) return;  // what had the focus has it again
    const again = (line && body.querySelector(`.pl-line[data-entry="${line}"]`)) || body;
    const el = label && [...again.querySelectorAll('button, [data-act]')].find(x => (x.getAttribute('aria-label') || x.title) === label);
    (el || body.querySelector('.album-back')).focus({ preventScroll: true, focusVisible: seen });
  }

  function _facts() {
    const { items } = page;
    if (page.decade !== undefined && page.tracks > items.length) { $('playlist-facts').innerHTML = _chip(inIt(page.tracks)) + _chip(fmtLength(page.duration)); return; }  // only its first ones are here
    $('playlist-facts').innerHTML = items.length ? _chip(inIt(items.length, items.filter(isEpisode).length)) + _chip(fmtLength(items.reduce((sum, i) => sum + (i.can_play === false ? 0 : i.duration), 0))) : _chip(say(page.decade === undefined ? 'playlists.no_tracks_yet' : 'decades.none'));
  }

  function _lineHtml(i) {
    const words = _words(), fixed = page.decade !== undefined;
    const gone = !canPlay(i), episode = isEpisode(i), title = episode ? titleBeside(i) : i.title, goesOn = episode && !gone && Podcasts.begun(i);
    const art = i.art_hash ? `<img src="/art/${esc(i.art_hash)}-300.jpg" alt="" loading="lazy" class="w-10 h-10 rounded object-cover">`
      : `<span class="w-10 h-10 rounded bg-surface flex items-center justify-center"><i class="bi ${episode ? 'bi-mic' : 'bi-vinyl'} text-outline-v"></i></span>`;
    const sub = episode ? (gone ? esc(say(i.why === 'gone' ? 'playlists.episode_gone' : Podcasts.off() ? 'playlists.podcasts_off' : 'playlists.not_followed')) : Podcasts.beside(Podcasts.link(i, true), i, goesOn ? Podcasts.leftText(i) : ''))
      : gone ? esc(say('playlists.file_gone')) : [i.artist && artistLink(i.artist), albumLink(i, true), i.year].filter(Boolean).join(' · ');
    return `
      <div class="pl-line${fixed ? ' pl-fixed' : ''}${gone ? ' gone' : ''}" data-entry="${i.item}"${gone ? '' : ` data-track-id="${i.id}" title="${words.from}"`}>
        ${fixed ? '' : `<button class="pl-handle" title="${words.move}" aria-haspopup="menu" aria-expanded="false" aria-label="${esc(say('playlists.move_about', { title }))}"><i class="bi bi-grip-vertical"></i></button>`}
        <span class="line-art">${art}</span>
        <div class="pl-text min-w-0">
          <p ${gone ? 'data-act="row" tabindex="0"' : rowKey([title, i.artist].filter(Boolean).join(', '))} data-slide class="pl-title text-sm text-on-surface truncate">${esc(title)}</p>
          <p class="text-xs text-on-surface-v truncate">${sub}</p>
          ${goesOn ? Podcasts.bar(i) : ''}
        </div>
        <span class="track-end">
          ${gone ? '' : `<span class="font-label text-sm text-on-surface-v tabular-nums">${episode ? (i.duration ? fmtHours(i.duration) : '') : fmtDuration(i.duration)}</span>`}
          <span class="track-buttons">${gone ? '' : heartButton(episode ? 'episode' : 'track', i.id, i.liked, '', title)}
            ${fixed ? '' : `<button class="track-action pl-out" title="${words.out}" aria-label="${esc(say('common.remove_name', { name: title }))}"><i class="bi bi-x-lg"></i></button>`}</span>
        </span>
      </div>`;
  }

  function _drawLines() {
    const box = $('playlist-lines');
    _facts();
    more?.disconnect();
    if (!page.items.length) {
      if (page.decade !== undefined) { box.innerHTML = ''; return; }  // the line above says what will be here
      box.innerHTML = `<div class="bg-surface-low rounded-lg text-center px-6 py-12"><p class="text-on-surface">${esc(say('playlists.empty'))}</p>
        <p class="text-sm text-on-surface-v mt-2 mb-5">${esc(say('playlists.empty_about'))}</p>
        <a class="btn-ghost-new" href="#library">${esc(say('playlists.to_albums'))}</a></div>`;
      return;
    }
    const gone = page.items.filter(isLost).length;
    shown = Math.min(page.items.length, Math.max(shown, PART));
    Keys.keep(box, () => {
      box.innerHTML = `${gone ? `<div class="pl-gone" role="note"><i class="bi bi-exclamation-circle"></i>
          <span class="flex-1">${esc(say('playlists.lost', { n: gone }))}</span>
          <button data-on-click="Playlists.removeGone()">${esc(say('playlists.lost_remove', { n: gone }))}</button></div>` : ''}
        <div data-rows class="pl-lines bg-surface-low rounded-lg px-3 py-1">${page.items.slice(0, shown).map(_lineHtml).join('')}</div>
        ${shown < page.items.length ? '<div id="playlist-more" class="h-12"></div>' : page.decade !== undefined && page.tracks > page.items.length ? `<p class="mt-4 text-sm text-on-surface-v">${esc(say('decades.first', { shown: page.items.length, total: page.tracks }))}</p>` : ''}`;
    });
    mark();
    const end = $('playlist-more');
    if (!end) return;
    more = new IntersectionObserver(es => {
      if (drag?.on() || !es.some(e => e.isIntersecting)) return;
      shown += PART;
      _drawLines();
    }, { rootMargin: '1200px' });
    more.observe(end);
  }

  /** The line that plays: every line of that track, as a queue does not say which playlist it came from. */
  function mark() {
    Decades.mark();
    const id = playerState?.track?.id;
    document.querySelectorAll('.pl-line[data-track-id]').forEach(row => {
      const on = Number(row.dataset.trackId) === id, title = row.querySelector('[data-act="row"]');
      row.classList.toggle('current', on);
      const art = row.querySelector('.line-art'), icon = art.querySelector('.playing-icon');
      if (on && !icon) art.insertAdjacentHTML('beforeend', PlayingIcon.html());
      else if (!on) icon?.remove();
      if (on) title.setAttribute('aria-current', 'true');
      else title.removeAttribute('aria-current');
    });
  }

  /** A heart was tapped (album.js showLike), here or in another list: the lines drawn later know it. */
  function liked(id, on) {
    for (const i of page?.items || []) if (i.id === id) i.liked = on;
  }

  /** How far somebody got in an episode has changed, or whom they follow (podcasts.js). */
  function placesChanged() {
    if (page?.items.some(isEpisode)) _touched(page.id);
  }

  /** The episode that plays, when the open playlist has it: its place moves on (podcasts.js). */
  const episodeHere = id => page?.items.find(i => i.id === id && canPlay(i));

  function linesAgain() {
    if (drag?.on() || !page?.items.some(isEpisode)) return;
    const on = episodeHere(playerState?.track?.id);
    for (const i of page.items) if (on && i.id === on.id) i.position = on.position;  // it may be in it twice
    _drawLines();
  }

  const play = (how = {}) => page && playerCommand('play', { playlist: page.id, ...how });
  const queue = () => page && _queueAdd({ playlist: page.id }, 'end');

  /** A change of the open playlist: `apply` makes the new lines of the old ones. Shown at once; what was not done goes back when all have their answer. */
  async function _change(what, body, apply) {
    const p = page, flow = flows.get(p) || { waiting: 0, failed: false, sure: p.items };  // sure: the lines as the server has confirmed them
    flows.set(p, flow);
    flow.waiting++;
    const playable = p.items.some(canPlay);
    p.items = apply(p.items);
    if (playable !== p.items.some(canPlay)) _drawPage(); else _drawLines();
    const answer = await _inTurn(`/${p.id}/${what}`, body);
    _changed();
    if (answer) flow.sure = apply(flow.sure);
    else flow.failed = true;
    if (!--flow.waiting) flows.delete(p);
    if (page !== p) {  // left, and maybe here again with what the server knew before
      _touched(p.id);
      return answer;
    }
    if (!flow.waiting && flow.failed) {
      drag?.cancel();  // its places are those of the lines that go now
      p.items = flow.sure;
      _drawPage();
      PopMenu.undone();
    }
    // the next `rev` is not always mine: after a change made elsewhere, mine may have been nothing new, which does not count. Then the lines differ
    // in number, or, after a move, in their order, which the answer does not say: read again once all is quiet
    if (!answer || (answer.rev !== p.rev + 1 && answer.rev !== p.rev) || answer.tracks !== flow.sure.length || what === 'move') stale = true;
    if (answer) {
      const covers = String(p.covers) !== String(answer.covers);
      Object.assign(p, answer);
      if (covers) document.querySelector('#playlist-body .pl-cover').innerHTML = _mosaicHtml(p.covers.map(art_hash => ({ art_hash })), ICON);
    }
    _catchUp();
    return answer;
  }

  async function _takeOut(items, words) {
    const { id } = page;
    if (!await _change('remove', { items }, lines => lines.filter(i => !items.includes(i.item)))) return;
    _told(words, say('common.undo'), async () => {
      await _inTurn(`/${id}/put_back`, { items });
      _touched(id);  // without an answer too: it may have been done
      _changed();
    });
  }

  function removeGone() {
    const items = page.items.filter(isLost).map(i => i.item);
    _takeOut(items, say('playlists.removed_tracks', { n: items.length }));
  }

  // ── the order: a line is dragged by its handle, or moved with the arrow keys while the handle has the focus ──

  let drag = null;  // LineDrag (linedrag.js), once the first playlist is open

  /** The line `from` goes to the place `to`: behind the one that is before it then. */
  function _move(from, to) {
    const { item } = page.items[from], others = page.items.filter(i => i.item !== item), after = to ? others[to - 1].item : 0;
    _change('move', { items: [item], after }, lines => {
      const rest = lines.filter(i => i.item !== item), at = after ? rest.findIndex(i => i.item === after) + 1 : 0;
      return [...rest.slice(0, at), ...lines.filter(i => i.item === item), ...rest.slice(at)];
    });
  }

  /** Let go where it was. */
  function _stayed() {
    const end = $('playlist-more');
    if (end) {  // it may have come near meanwhile: looked at again
      more.unobserve(end);
      more.observe(end);
    }
    _catchUp();
  }

  /** One place, not by dragging. */
  function _step(from, to) {
    if (to >= shown) shown = to + 1;
    _move(from, to);
    _tellPlace(to);
  }
  const _tellPlace = at => sayAgain('playlist-say', say('playlists.moved', { title: shownTitle(page.items[at]), n: at + 1, total: page.items.length }));

  function _moveMenu(handle) {
    const { id } = page, item = Number(handle.closest('.pl-line').dataset.entry), at = () => (page?.id === id ? page.items.findIndex(i => i.item === item) : -1);  // read again meanwhile: another `page`, the same playlist
    MoveMenu(item, {
      title: shownTitle(page.items[at()]), place: () => [at(), page?.items?.length || 0], move: to => _step(at(), to), tell: () => _tellPlace(at()),
      grip: () => $('playlist-body').querySelector(`.pl-line[data-entry="${item}"] .pl-handle`),
    });
  }

  function _listen() {
    const box = $('playlist-body');
    drag = LineDrag(box, { line: '.pl-line', handle: '.pl-handle', moved: _move, stayed: _stayed, tapped: _moveMenu });
    box.addEventListener('click', e => {
      const row = e.target.closest('.pl-line');
      if (!row || e.target.closest('.pl-handle, .heart-btn')) return;
      const item = Number(row.dataset.entry), line = page.items.find(i => i.item === item);
      if (!line) return;
      if (e.target.closest('.pl-out')) {
        if (e.detail < 2) _takeOut([item], say('playlists.removed', { title: shownTitle(line) }));  // the second press of a double click falls on the line after it
      }
      else if (canPlay(line)) play({ item });
    });
    box.addEventListener('keydown', e => {
      const by = { ArrowUp: -1, ArrowDown: 1 }[e.key];
      if (!by || !e.target.closest('.pl-handle')) return;
      e.preventDefault();  // the list's own arrows (keys.js) go from line to line
      const item = Number(e.target.closest('.pl-line').dataset.entry), from = page.items.findIndex(i => i.item === item), to = from + by;
      if (from < 0 || to < 0 || to >= page.items.length) return;
      _step(from, to);
      document.activeElement?.scrollIntoView({ block: 'nearest' });
    });
    document.addEventListener('keydown', _escape);
    window.addEventListener('pagehide', _sendAll);
    document.addEventListener('visibilitychange', () => {
      if (!document.hidden && currentView === 'playlist' && page && !drag?.on()) _read(page.id, true);
    });
  }

  function _escape(e) {
    if (currentView === 'playlist' && e.key === 'Escape' && !AppModal.top() && !queueIsOpen() && !e.target.closest?.('input, select')) close();
  }

  // ── a name, and a question ───────────────────────────────

  function _name(title, sub, name, button, then) {
    naming = then;
    $('playlist-name-title').textContent = title;
    $('playlist-name-sub').textContent = sub;
    const field = $('playlist-name-field');
    field.value = name;
    $('playlist-name-save').textContent = button;
    $('playlist-name-save').disabled = false;  // the name before was sent with it
    typed();
    AppModal.show('playlist-name');
    field.focus();
    field.select();
  }

  function typed() { Locked.set($('playlist-name-save'), $('playlist-name-field').value.trim() ? '' : say('playlists.type_name')); }

  async function named() {
    const name = $('playlist-name-field').value.trim(), save = $('playlist-name-save');
    if (!name || save.disabled) return;
    save.disabled = true;  // once
    const mine = naming, done = await mine(name);
    if (naming !== mine) return;  // closed meanwhile, and open for something else
    if (done) AppModal.hide('playlist-name');
    else save.disabled = false;
  }

  function _ask(title, words, button, then) {
    answering = then;
    $('playlist-ask-title').textContent = title;
    $('playlist-ask-text').textContent = words;
    $('playlist-ask-yes').textContent = button;
    AppModal.show('playlist-ask');
  }

  function yes() {
    AppModal.hide('playlist-ask');
    answering?.();
    answering = null;
  }

  /** A line that says what was done, with one thing to do about it. One at a time: an Undo is about the last thing. */
  function _told(text, button, run, kind = 'done') {
    Toasts.show({ text, kind, key: 'playlist', action: [button, run] });
  }

  /** What has gone since the page showed it is not in it: that is said. `ids`: what was asked for. */
  const ADDED = ['playlists.added', 'playlists.added_without', 'playlists.added_without_any'], SAVED = ['playlists.saved_as', 'playlists.saved_without', 'playlists.saved_without_any'];
  const _done = ([all, without, any], p, ids = []) => say(!p.missing ? all : ids.some(Podcasts.isOne) ? any : without, { name: p.name, n: p.missing });

  /** A new one, empty or with `what`: { track_ids } or { album_id }. The page of an empty one opens. */
  function make(what = null, title = say('playlists.new'), sub = '', name = '') {
    const id = chance();  // sent twice, as an answer was lost: one playlist
    const save = async name => {
      const ids = what?.track_ids || [], parts = OUTSIDE && ids.length > AT_ONCE, who = person;
      let p = await _post('', { name, id, ...(parts ? {} : what) });
      if (!p) return false;
      for (let at = 0; parts && at < ids.length; at += AT_ONCE) {
        const some = ids.slice(at, at + AT_ONCE);
        // the same `once` when Save is pressed again: what is there already counts once
        const more = await _post(`/${id}/add`, { track_ids: some, once: `${id}-${at}` }, undefined, who, p);
        if (who !== person) return false;
        if (!more) {
          const there = naming === save && $('playlist-name').classList.contains('app-modal-visible');
          _changed();
          _told(there ? say('playlists.not_all_again') : say('playlists.not_all', { name: p.name }), say('common.open'), () => { if (there) AppModal.hide('playlist-name'); open(id); }, 'error');
          return false;
        }
        p = { ...more, missing: Math.max(0, ids.length - more.tracks) };  // counted at the end: a part that was there already does not say what it lacked
      }
      _changed();
      if (what) _told(_done(SAVED, p, what.track_ids), say('common.open'), () => open(p.id));
      else open(p.id);
      return true;
    };
    _name(title, sub, name, say(what ? 'common.save' : 'playlists.create'), save);
  }

  function rename() {
    const p = page;
    _name(say('playlists.rename'), '', p.name, say('common.save'), async name => {
      const answer = await _inTurn(`/${p.id}/rename`, { name });
      if (!answer) return false;
      _changed();
      if (page?.id === p.id) {
        Object.assign(page, answer);
        $('playlist-title').textContent = answer.name;
        _touched(p.id);  // the name it had already does not count as a change: the next `rev` may be of one made elsewhere
      }
      return true;
    });
  }

  function remove() {
    const p = page;
    _ask(say('playlists.ask_delete', { name: p.name }), say('playlists.ask_delete_about'), say('common.delete'), async () => {
      if (!await _inTurn(`/${p.id}/delete`)) return;
      askedAt = 0;
      if (page?.id === p.id && currentView === 'playlist') {
        page = null;
        fromApp = false;
        location.replace('#library/playlists');  // Back does not lead to a page that is gone
      } else _changed();
      _told(say('playlists.is_deleted', { name: p.name }), say('common.undo'), async () => {
        await _inTurn(`/${p.id}/restore`);
        _changed();
      });
    });
  }

  // ── Add to a playlist ────────────────────────────────────

  /** `begins`: what a new playlist would begin with, in words. */
  async function _choose(what, name, begins, track) {
    adding = { what, begins, once: chance() };
    const mine = adding;
    $('playlist-add-sub').textContent = name;
    $('playlist-add-list').innerHTML = '';
    AppModal.show('playlist-add');
    let all;
    try {
      all = await apiGet(`/api/playlists${track ? `?track=${track}` : ''}`);
    } catch (e) {
      if (adding === mine) $('playlist-add-list').innerHTML = `<p class="text-sm text-danger p-2">${esc(failureText(e))}</p>`;
      return;
    }
    if (adding !== mine) return;
    $('playlist-add-list').innerHTML = `
      <button class="pl-pick" data-on-click="Playlists.addToNew()"><span class="pl-covers"><span class="pl-new"><i class="bi bi-plus-lg"></i></span></span><b class="text-sm">${esc(say('playlists.new'))}</b></button>
      ${all.playlists.filter(p => p.decade === undefined).map(p => `<button class="pl-pick" data-playlist="${esc(p.id)}" data-on-click="Playlists.addTo(this)">${_mosaic(p)}
        <span class="min-w-0 flex-1"><span class="block text-sm text-on-surface truncate">${esc(p.name)}</span>
          <span class="block text-xs text-on-surface-v">${esc(inIt(p.tracks, p.episodes) || say('playlists.no_tracks_yet'))}</span></span>
        ${p.has ? `<i class="bi bi-check-lg text-lg text-primary" role="img" aria-label="${esc(say('playlists.is_in'))}" title="${esc(say('playlists.is_in'))}"></i>` : ''}</button>`).join('')}`;
  }

  const _with = title => title && say('playlists.with', { title });

  function addTrack(id, el) {
    const row = el.closest('[data-track-id]')?.querySelector('[data-act="row"]'), said = row?.getAttribute('aria-label') || '';
    const title = row?.textContent.trim() || said, artist = said.startsWith(`${title}, `) ? said.slice(title.length + 2) : '';
    _choose({ track_ids: [id] }, [title, artist].filter(Boolean).join(' · '), _with(title), id);
  }

  const addEpisode = (e, podcast) => _choose({ track_ids: [e.id] }, [shownTitle(e), podcast].filter(Boolean).join(' · '), _with(shownTitle(e)), e.id);

  function addAlbum(id) {
    const a = _currentAlbum?.id === id ? _currentAlbum : albums.find(x => x.id === id);
    _choose({ album_id: id }, a ? `${a.title} · ${say('count.tracks', { n: a.track_count })}` : '', a ? say('playlists.with_album', { n: a.track_count, title: a.title }) : '');
  }

  function addToNew() {
    const { what, begins } = adding;
    AppModal.hide('playlist-add');
    make(what, say('playlists.new'), begins);
  }

  async function addTo(el) {
    const id = el.dataset.playlist, mine = adding, { what, once } = mine;
    el.disabled = true;
    const p = await _inTurn(`/${id}/add`, { ...what, once });
    el.disabled = false;
    _changed();
    _touched(id);  // without an answer too: it may have been done
    if (!p) return;
    if (adding === mine) AppModal.hide('playlist-add');  // else it was closed, and is open for something else now
    _told(_done(ADDED, p, what.track_ids), say('common.undo'), async () => {
      await _inTurn(`/${id}/remove`, { items: p.added });
      _touched(id);
      _changed();
    });
  }

  /** What plays and what comes next, from Up next (player.js). */
  function save(trackIds) {
    const day = Texts.date(new Date(), 'weekday_month');
    make({ track_ids: trackIds }, say('playlists.save_as'), say('playlists.save_as_about', { what: inIt(trackIds.length, trackIds.filter(Podcasts.isOne).length) }), day);
  }

  // ── the buttons of a track, in any list ──────────────────

  let said = null;  // the words that are the same on each line of a list, for HTML: once for a language
  function _words() {
    if (said?.language !== Texts.language()) {
      const w = key => esc(say(key));
      said = { language: Texts.language(), next: w('queue.play_next'), end: w('queue.add'), add: w('playlists.add_to'), more: w('common.more'), from: w('queue.play_from'), move: w('common.move_how'), out: w('common.remove') };
    }
    return said;
  }

  const _three = (id, w = _words()) => `<button class="track-action track-wide" data-on-click="queueTracks([${id}], 'next')" title="${w.next}"><i class="bi bi-arrow-return-right"></i></button>
      <button class="track-action track-wide" data-on-click="queueTracks([${id}], 'end')" title="${w.end}"><i class="bi bi-plus-lg"></i></button>
      <button class="track-action track-wide" data-on-click="Playlists.addTrack(${id}, this)" title="${w.add}"><i class="bi ${ICON}"></i></button>`;
  const _dots = (id, cls, icon, says = '', w = _words()) => `<button class="track-action ${cls}" data-says="${esc(says)}" data-on-click="Playlists.trackMenu(this, ${id})" title="${w.more}" aria-label="${w.more}" aria-haspopup="menu" aria-expanded="false"><i class="bi ${icon}"></i></button>`;

  /** Play next, Add to queue, Add to a playlist; on a phone one button with these three. */
  const trackButtons = id => `${_three(id)}
      ${_dots(id, 'track-menu', 'bi-three-dots')}`;

  /** The same in an album's list: the dots for a finger and in the drawer. `says`: a line under the title in their menu. */
  const lineButtons = (id, says) => `${_three(id)}
      ${_dots(id, 'track-dots', 'bi-three-dots-vertical', says)}`;

  const forAdding = run => [{ name: say('playlists.add_to'), icon: ICON, run }];

  /** The whole title is at its top: a line shows two lines of it at most, and some are a tracklist. */
  function trackMenu(el, id) {
    const row = el.closest('[data-track-id]'), title = row?.querySelector('[data-act="row"]')?.textContent, album = Number(row?.dataset.album);
    PopMenu.toggle(el, `track:${id}`, () => [
      ...(title ? [{ head: title, says: el.dataset.says }] : []),
      { name: say('queue.play_next'), icon: 'bi-arrow-return-right', run: () => queueTracks([id], 'next') },
      { name: say('queue.add'), icon: 'bi-plus-lg', run: () => queueTracks([id], 'end') },
      ...forAdding(() => addTrack(id, el)),
      ...(album ? [{ name: say('album.go_to'), icon: 'bi-vinyl', run: () => showAlbum(album, id) }] : []),  // not on the album's own page
    ]);
  }

  function setSortBy(value) {
    sort = value;
    localStorage.setItem('wp.playlistSort', value);
  }

  /** Another person listens here now (profiles.js): their own ones. */
  function again() {
    drag?.cancel();
    person++;
    seq++;
    opened++;
    lists = deleted = null;
    askedAt = 0;
    Decades.otherPerson();
    Toasts.close('playlist');  // its Undo is about somebody else's
    for (const id of ['playlist-add', 'playlist-name', 'playlist-ask']) AppModal.hide(id);
    if (currentView === 'playlist') {
      page = null;
      fromApp = false;
      location.replace('#library/playlists');
    } else page = null;
    for (const id of ['playlist-body', 'playlist-add-list']) if ($(id)) $(id).innerHTML = '';
    if (_onTab()) draw();
  }

  if ($('playlist-body')) _listen();  // the lab has the buttons of a track, not the page
  return {
    draw, decadesCame, started: (body, state) => Decades.begun(body, state), open, close, show, play, queue, rename, remove, removeGone, make, typed, named, yes, bringBack, purge, addTrack, addAlbum, addEpisode, addTo, addToNew, save,
    nameOf: id => (page?.id === id ? page : lists && lists.playlists?.find(p => p.id === id))?.name || Decades.playlistName(id),
    trackButtons, lineButtons, trackMenu, forAdding, mark, liked, placesChanged, episodeHere, linesAgain, again, setSort: setSortBy, sort: () => sort,
    get SORTS() { return [['changed', esc(say('playlists.sort_changed'))], ['name', esc(say('playlists.sort_name'))]]; },  // for HTML (browse.js)
  };
})();

Acts.of('Playlists', Playlists, 'addTo addToNew addTrack bringBack close make named open play purge queue remove removeGone rename trackMenu typed yes');
