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
  const EDGE = 90;           // px: a line dragged this near to the top or the bottom scrolls the page
  const AT_ONCE = 4000;      // tracks in one request outside, where it may have 64 KB
  const SORTS = [['changed', 'Recent'], ['name', 'Name']];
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

  const plural = (n, one) => `${n.toLocaleString()} ${one}${n === 1 ? '' : 's'}`;
  const chance = () => Array.from(crypto.getRandomValues(new Uint8Array(16)), b => b.toString(16).padStart(2, '0')).join('');
  const place = id => `#playlist/${id}`;
  /** "5 tracks, 2 episodes": what is in it; '' when nothing is. */
  const inIt = (tracks, episodes = 0) => [tracks > episodes && plural(tracks - episodes, 'track'), episodes && plural(episodes, 'episode')].filter(Boolean).join(', ');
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
      toast(words ? answer.error[0].toUpperCase() + answer.error.slice(1) : failureText({ status: r.status }, 'It is not there any more'), 'error');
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
        <p class="font-body text-xs text-on-surface-v mt-1">${inIt(p.tracks, p.episodes) || 'No tracks yet'}</p>
        ${p.tracks ? `<p class="font-label text-3xs text-outline uppercase tracking-widest mt-1">${fmtLength(p.duration)}</p>` : ''}
      </button>`;
  }

  /** The tab, or the place for deleted ones, in the Library's body (browse.js). */
  function draw() {
    const box = $('browse-body');
    if (Date.now() - askedAt > AGAIN_AFTER || askedFor !== browseValue) load();
    if (browseValue === 'deleted') return _drawDeleted(box);
    if (!lists) {
      box.innerHTML = lists === null ? '<div class="text-center py-8"><div class="inline-block w-6 h-6 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></div></div>'
        : '<p class="text-sm text-danger">Could not load the playlists.</p>';
      return;
    }
    const q = foldText(_filterText());
    const list = lists.playlists.filter(p => !q || foldText(p.name).includes(q));
    if (sort === 'name') list.sort((x, y) => _cmp(x.name, y.name));
    const gone = lists.deleted && !q ? `
      <a class="pl-deleted" href="#library/playlists/deleted"><i class="bi bi-trash3"></i><span>Deleted playlists</span>
        <span class="text-outline tabular-nums">${lists.deleted}</span><i class="bi bi-chevron-right text-xs"></i></a>` : '';
    if (!lists.playlists.length) {
      box.innerHTML = `<div class="text-center py-16"><i class="bi ${ICON} text-5xl text-outline block mb-5"></i>
        <h4 class="text-on-surface font-medium text-lg">No playlists yet</h4>
        <p class="text-sm text-on-surface-v mt-2 mb-6">Make one here, or add tracks and albums from their menus.</p>
        <button class="btn-primary-new" data-on-click="Playlists.make()">New playlist</button></div>${gone}`;
      return;
    }
    const make = `<button class="browse-card group" data-on-click="Playlists.make()"><span class="pl-new"><i class="bi bi-plus-lg"></i></span>
        <h3 class="font-headline font-bold text-sm leading-tight text-on-surface truncate mt-3">New playlist</h3></button>`;
    box.innerHTML = !list.length ? '<p class="text-sm text-outline">Nothing matches.</p>'
      : `<div class="${_CARD_GRID}">${q ? '' : make}${list.map(_cardHtml).join('')}</div>${gone}`;
  }

  const _onTab = () => browseMode === 'playlists' && currentView === 'library';

  async function load() {
    askedAt = Date.now();
    askedFor = browseValue;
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
          <span class="block text-xs text-on-surface-v">${inIt(p.tracks, p.episodes) || 'No tracks'} · ${plural(p.days_left, 'day')} left</span></span>
        <span class="flex flex-wrap justify-end gap-2">
          <button class="btn-ghost-new" data-id="${esc(p.id)}" data-on-click="Playlists.bringBack(this.dataset.id)">Bring back</button>
          <button class="btn-ghost-new" data-id="${esc(p.id)}" data-on-click="Playlists.purge(this.dataset.id)">Delete for good</button></span>
      </div>`;
    box.innerHTML = `${_browseHeaderHtml([['Playlists', browseHash('playlists', '')]], 'Deleted playlists', '')}
      <p class="text-sm text-on-surface-v -mt-4 mb-5">They stay here for 30 days, then they are gone. Their tracks stay in your library.</p>
      ${deleted === null ? '' : !deleted ? '<p class="text-sm text-danger">Could not load the playlists.</p>'
        : list.length ? `<div class="bg-surface-low rounded-lg p-2 max-w-3xl">${list.map(row).join('')}</div>` : `<p class="text-sm text-outline">${q ? 'Nothing matches.' : 'Nothing here.'}</p>`}`;
  }

  async function bringBack(id) {
    const p = await _inTurn(`/${id}/restore`);
    if (!p) return _changed();
    _told(`${p.name} is back`, 'Open', () => open(id));
    _changed();
  }

  function purge(id) {
    const p = deleted?.playlists.find(x => x.id === id);
    if (!p) return;
    _ask(`Delete ${p.name} for good?`, 'It cannot be brought back.', 'Delete for good', async () => {
      if (await _inTurn(`/${id}/purge`)) toast(`${p.name} is gone`);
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
      toast(failureText(e, 'This playlist is not there any more'), 'error');
      page = null;
      location.hash = '#library/playlists';
      return false;
    }
    if (mine !== opened || currentView !== 'playlist') return null;
    if (page && (drag || waiting || at !== changes)) {  // it was read before a change was made here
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
    if (!stale || waiting || drag || !page || currentView !== 'playlist') return;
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
    const p = page, y = window.scrollY, here = p.items.some(canPlay);
    $('playlist-body').innerHTML = `
      <div class="mb-6"><button class="album-back" data-on-click="Playlists.close()" title="Back (Esc)"><i class="bi bi-arrow-left text-lg"></i> Back</button></div>
      <div class="album-top">
        <div class="album-top-cover"><div class="album-cover pl-cover">${_mosaicHtml(p.covers.map(art_hash => ({ art_hash })), ICON)}</div></div>
        <div class="min-w-0 space-y-5">
          <div>
            <p class="font-label text-2xs uppercase tracking-[0.15em] font-bold text-primary mb-2">Playlist</p>
            <h3 class="font-headline font-bold text-3xl @xl:text-4xl @5xl:text-5xl text-on-surface tracking-tight leading-tight line-clamp-3 break-words" id="playlist-title">${esc(p.name)}</h3>
          </div>
          <div id="playlist-facts" class="flex flex-wrap gap-1.5"></div>
          <div class="flex flex-wrap items-center gap-2">
            ${here ? `<button class="btn-primary-new btn-compact" data-on-click="Playlists.play()" aria-label="Play"><i class="bi bi-play-fill text-lg"></i><span>Play</span></button>
            <button class="btn-ghost-new btn-compact" data-on-click="Playlists.play({ shuffle: true })" title="Play it in a random order" aria-label="Shuffle"><i class="bi bi-shuffle"></i><span>Shuffle</span></button>
            <button class="btn-ghost-new btn-compact" data-on-click="Playlists.queue()" title="Add to the end of the queue" aria-label="Add to queue"><i class="bi bi-plus-lg"></i><span>Add to queue</span></button>` : ''}
            <button class="btn-ghost-new btn-compact" data-on-click="Playlists.rename()" title="Rename" aria-label="Rename"><i class="bi bi-pencil"></i><span>Rename</span></button>
            <button class="btn-ghost-new btn-compact" data-on-click="Playlists.remove()" title="Delete" aria-label="Delete"><i class="bi bi-trash3"></i><span>Delete</span></button>
          </div>
        </div>
      </div>
      <div id="playlist-lines" class="mt-10"></div>`;
    _drawLines();
    window.scrollTo(0, y);
    if (!at) return;  // what had the focus has it again
    const again = (line && body.querySelector(`.pl-line[data-entry="${line}"]`)) || body;
    const el = label && [...again.querySelectorAll('button, [data-act]')].find(x => (x.getAttribute('aria-label') || x.title) === label);
    (el || body.querySelector('.album-back')).focus({ preventScroll: true, focusVisible: seen });
  }

  function _facts() {
    const { items } = page;
    $('playlist-facts').innerHTML = items.length ? _chip(inIt(items.length, items.filter(isEpisode).length)) + _chip(fmtLength(items.reduce((sum, i) => sum + (i.can_play === false ? 0 : i.duration), 0))) : _chip('No tracks yet');
  }

  function _lineHtml(i) {
    const gone = !canPlay(i), episode = isEpisode(i), title = episode ? titleBeside(i) : i.title, goesOn = episode && !gone && Podcasts.begun(i);
    const art = i.art_hash ? `<img src="/art/${esc(i.art_hash)}-300.jpg" alt="" loading="lazy" class="w-10 h-10 rounded object-cover">`
      : `<span class="w-10 h-10 rounded bg-surface flex items-center justify-center"><i class="bi ${episode ? 'bi-mic' : 'bi-vinyl'} text-outline-v"></i></span>`;
    const sub = episode ? (gone ? (i.why === 'gone' ? 'Its podcast no longer has it' : Podcasts.off() ? 'Podcasts are turned off' : 'You no longer follow its podcast') : [Podcasts.link(i, true), goesOn && esc(Podcasts.leftText(i))].filter(Boolean).join(' · '))
      : gone ? 'Its file is gone' : [i.artist && artistLink(i.artist), albumLink(i, true)].filter(Boolean).join(' · ');
    return `
      <div class="pl-line${gone ? ' gone' : ''}" data-entry="${i.item}"${gone ? '' : ` data-track-id="${i.id}" title="Play from here"`}>
        <button class="pl-handle" title="Move" aria-label="Move ${esc(title)}: arrow keys, up or down"><i class="bi bi-grip-vertical"></i></button>
        <span class="line-art">${art}</span>
        <div class="pl-text min-w-0">
          <p ${gone ? 'data-act="row" tabindex="0"' : rowKey([title, i.artist].filter(Boolean).join(', '))} data-slide class="pl-title text-sm text-on-surface truncate">${esc(title)}</p>
          <p class="text-xs text-on-surface-v truncate">${sub}</p>
          ${goesOn ? Podcasts.bar(i) : ''}
        </div>
        <span class="track-end">
          ${gone ? '' : `<span class="font-label text-sm text-on-surface-v tabular-nums">${episode ? (i.duration ? fmtHours(i.duration) : '') : fmtDuration(i.duration)}</span>`}
          <span class="track-buttons">${gone ? '' : heartButton(episode ? 'episode' : 'track', i.id, i.liked)}
            <button class="track-action pl-out" title="Remove" aria-label="Remove ${esc(title)}"><i class="bi bi-x-lg"></i></button></span>
        </span>
      </div>`;
  }

  function _drawLines() {
    const box = $('playlist-lines');
    _facts();
    more?.disconnect();
    if (!page.items.length) {
      box.innerHTML = `<div class="bg-surface-low rounded-lg text-center px-6 py-12"><p class="text-on-surface">Nothing in it yet.</p>
        <p class="text-sm text-on-surface-v mt-2 mb-5">On any track or album, choose “Add to a playlist”.</p>
        <a class="btn-ghost-new" href="#library">Go to the albums</a></div>`;
      return;
    }
    const gone = page.items.filter(isLost).length;
    shown = Math.min(page.items.length, Math.max(shown, PART));
    Keys.keep(box, () => {
      box.innerHTML = `${gone ? `<div class="pl-gone" role="note"><i class="bi bi-exclamation-circle"></i>
          <span class="flex-1">${gone === 1 ? '1 track is no longer in the library. It is skipped.' : `${gone.toLocaleString()} tracks are no longer in the library. They are skipped.`}</span>
          <button data-on-click="Playlists.removeGone()">${gone === 1 ? 'Remove it' : 'Remove them'}</button></div>` : ''}
        <div data-rows class="pl-lines bg-surface-low rounded-lg px-3 py-1">${page.items.slice(0, shown).map(_lineHtml).join('')}</div>
        ${shown < page.items.length ? '<div id="playlist-more" class="h-12"></div>' : ''}`;
    });
    mark();
    const end = $('playlist-more');
    if (!end) return;
    more = new IntersectionObserver(es => {
      if (drag || !es.some(e => e.isIntersecting)) return;
      shown += PART;
      _drawLines();
    }, { rootMargin: '1200px' });
    more.observe(end);
  }

  /** The line that plays: every line of that track, as a queue does not say which playlist it came from. */
  function mark() {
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
    if (drag || !page?.items.some(isEpisode)) return;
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
      if (drag) _drop(false);  // its places are those of the lines that go now
      p.items = flow.sure;
      _drawPage();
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
    _told(words, 'Undo', async () => {
      await _inTurn(`/${id}/put_back`, { items });
      _touched(id);  // without an answer too: it may have been done
      _changed();
    });
  }

  function removeGone() {
    const items = page.items.filter(isLost).map(i => i.item);
    _takeOut(items, items.length === 1 ? 'Removed 1 track' : `Removed ${items.length.toLocaleString()} tracks`);
  }

  // ── the order: a line is dragged by its handle, or moved with the arrow keys while the handle has the focus ──

  let drag = null;  // { rows, row, from, to, h, y, scroll, at, moved, timer }

  /** The line `from` goes to the place `to`: behind the one that is before it then. */
  function _move(from, to) {
    const { item } = page.items[from], others = page.items.filter(i => i.item !== item), after = to ? others[to - 1].item : 0;
    _change('move', { items: [item], after }, lines => {
      const rest = lines.filter(i => i.item !== item), at = after ? rest.findIndex(i => i.item === after) + 1 : 0;
      return [...rest.slice(0, at), ...lines.filter(i => i.item === item), ...rest.slice(at)];
    });
  }

  function _follow() {
    const { rows, row, from, h } = drag;
    const dy = drag.at - drag.y + window.scrollY - drag.scroll;
    const to = Math.max(0, Math.min(rows.length - 1, from + Math.round(dy / h)));
    row.style.transform = `translateY(${Math.max(-from * h, Math.min((rows.length - 1 - from) * h, dy))}px)`;
    if (to === drag.to) return;
    for (let i = Math.min(to, drag.to, from); i <= Math.max(to, drag.to, from); i++) {
      if (i === from) continue;
      rows[i].style.transform = i > from && i <= to ? `translateY(${-h}px)` : i < from && i >= to ? `translateY(${h}px)` : '';
    }
    drag.to = to;
  }

  function _scrollAlong() {
    const bar = $('now-playing')?.getBoundingClientRect();
    const bottom = bar?.height ? Math.min(bar.top, innerHeight) : innerHeight;
    const by = !drag.moved ? 0 : drag.at < EDGE + 60 ? -1 : drag.at > bottom - EDGE ? 1 : 0;
    if (by) {
      window.scrollBy(0, by * 9);
      _follow();
    }
    drag.timer = requestAnimationFrame(_scrollAlong);
  }

  function _drop(keep) {
    const { rows, row, from, to, timer } = drag;
    cancelAnimationFrame(timer);
    drag = null;
    document.body.classList.remove('pl-dragging');
    row.classList.remove('dragged');
    rows.forEach(r => { r.style.transform = ''; });
    if (keep && to !== from) return _move(from, to);
    const end = $('playlist-more');
    if (end) {  // it may have come near meanwhile: looked at again
      more.unobserve(end);
      more.observe(end);
    }
    _catchUp();
  }

  function _listen() {
    const box = $('playlist-body');
    box.addEventListener('pointerdown', e => {
      const handle = e.target.closest('.pl-handle');
      if (!handle || e.button !== 0 || drag) return;
      const rows = [...box.querySelectorAll('.pl-line')], row = handle.closest('.pl-line'), from = rows.indexOf(row);
      handle.setPointerCapture(e.pointerId);
      drag = { rows, row, from, to: from, h: row.offsetHeight, y: e.clientY, at: e.clientY, scroll: window.scrollY, moved: false, timer: 0 };
      row.classList.add('dragged');
      document.body.classList.add('pl-dragging');
      drag.timer = requestAnimationFrame(_scrollAlong);
    });
    box.addEventListener('pointermove', e => {
      if (!drag) return;
      drag.at = e.clientY;
      drag.moved ||= Math.abs(drag.at - drag.y) > 4;  // a press alone moves nothing
      if (drag.moved) _follow();
    });
    box.addEventListener('pointerup', () => { if (drag) _drop(true); });
    box.addEventListener('pointercancel', () => { if (drag) _drop(false); });
    box.addEventListener('click', e => {
      const row = e.target.closest('.pl-line');
      if (!row || e.target.closest('.pl-handle, .heart-btn')) return;
      const item = Number(row.dataset.entry), line = page.items.find(i => i.item === item);
      if (!line) return;
      if (e.target.closest('.pl-out')) {
        if (e.detail < 2) _takeOut([item], `Removed ${shownTitle(line)}`);  // the second press of a double click falls on the line after it
      }
      else if (canPlay(line)) play({ item });
    });
    box.addEventListener('keydown', e => {
      const by = { ArrowUp: -1, ArrowDown: 1 }[e.key];
      if (!by || !e.target.closest('.pl-handle')) return;
      e.preventDefault();  // the list's own arrows (keys.js) go from line to line
      const item = Number(e.target.closest('.pl-line').dataset.entry), from = page.items.findIndex(i => i.item === item), to = from + by;
      if (from < 0 || to < 0 || to >= page.items.length) return;
      if (to >= shown) shown = to + 1;
      _move(from, to);
      $('playlist-say').textContent = `${shownTitle(page.items[to])}: ${to + 1} of ${page.items.length}`;
      document.activeElement?.scrollIntoView({ block: 'nearest' });
    });
    document.addEventListener('keydown', _escape);
    window.addEventListener('pagehide', _sendAll);
    document.addEventListener('visibilitychange', () => {
      if (!document.hidden && currentView === 'playlist' && page && !drag) _read(page.id, true);
    });
  }

  function _escape(e) {
    if (drag && e.key === 'Escape') { _drop(false); return; }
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
    typed();
    AppModal.show('playlist-name');
    field.focus();
    field.select();
  }

  function typed() { $('playlist-name-save').disabled = !$('playlist-name-field').value.trim(); }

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
  function _told(text, button, run) {
    Toasts.close('playlist');
    Toasts.show({ text, kind: 'done', key: 'playlist', actions: [[button, '', run]] });
  }

  /** What has gone since the page showed it is not in it: that is said. `ids`: what was asked for. */
  const _without = (p, ids = []) => (!p.missing ? '' : ids.some(Podcasts.isOne) ? `, without ${p.missing.toLocaleString()} no longer there`
    : `, without ${plural(p.missing, 'track')} no longer in the library`);

  /** A new one, empty or with `what`: { track_ids } or { album_id }. The page of an empty one opens. */
  function make(what = null, title = 'New playlist', sub = '', name = '') {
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
          _told(there ? 'Not all of it is saved yet: press Save again' : `Not all of ${p.name} is saved`, 'Open', () => { if (there) AppModal.hide('playlist-name'); open(id); });
          return false;
        }
        p = { ...more, missing: Math.max(0, ids.length - more.tracks) };  // counted at the end: a part that was there already does not say what it lacked
      }
      _changed();
      if (what) _told(`Saved as ${p.name}${_without(p, what.track_ids)}`, 'Open', () => open(p.id));
      else open(p.id);
      return true;
    };
    _name(title, sub, name, what ? 'Save' : 'Create', save);
  }

  function rename() {
    const p = page;
    _name('Rename the playlist', '', p.name, 'Save', async name => {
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
    _ask(`Delete ${p.name}?`, 'You can bring it back for 30 days.', 'Delete', async () => {
      if (!await _inTurn(`/${p.id}/delete`)) return;
      askedAt = 0;
      if (page?.id === p.id && currentView === 'playlist') {
        page = null;
        fromApp = false;
        location.replace('#library/playlists');  // Back does not lead to a page that is gone
      } else _changed();
      _told(`${p.name} is deleted`, 'Undo', async () => {
        await _inTurn(`/${p.id}/restore`);
        _changed();
      });
    });
  }

  // ── Add to a playlist ────────────────────────────────────

  async function _choose(what, name, title, track) {
    adding = { what, title, once: chance() };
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
      <button class="pl-pick" data-on-click="Playlists.addToNew()"><span class="pl-covers"><span class="pl-new"><i class="bi bi-plus-lg"></i></span></span><b class="text-sm">New playlist</b></button>
      ${all.playlists.map(p => `<button class="pl-pick" data-playlist="${esc(p.id)}" data-on-click="Playlists.addTo(this)">${_mosaic(p)}
        <span class="min-w-0 flex-1"><span class="block text-sm text-on-surface truncate">${esc(p.name)}</span>
          <span class="block text-xs text-on-surface-v">${inIt(p.tracks, p.episodes) || 'No tracks yet'}</span></span>
        ${p.has ? '<i class="bi bi-check-lg text-lg text-primary" role="img" aria-label="Is in it" title="Is in it"></i>' : ''}</button>`).join('')}`;
  }

  function addTrack(id, el) {
    const row = el.closest('[data-track-id]')?.querySelector('[data-act="row"]'), said = row?.getAttribute('aria-label') || '';
    const title = row?.textContent.trim() || said, artist = said.startsWith(`${title}, `) ? said.slice(title.length + 2) : '';
    _choose({ track_ids: [id] }, [title, artist].filter(Boolean).join(' · '), title, id);
  }

  const addEpisode = (e, podcast) => _choose({ track_ids: [e.id] }, [shownTitle(e), podcast].filter(Boolean).join(' · '), shownTitle(e), e.id);

  function addAlbum(id) {
    const a = _currentAlbum?.id === id ? _currentAlbum : albums.find(x => x.id === id);
    _choose({ album_id: id }, a ? `${a.title} · ${plural(a.track_count, 'track')}` : '', a ? `the ${plural(a.track_count, 'track')} of ${a.title}` : '');
  }

  function addToNew() {
    const { what, title } = adding;
    AppModal.hide('playlist-add');
    make(what, 'New playlist', title && `With ${title}`);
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
    _told(`Added to ${p.name}${_without(p, what.track_ids)}`, 'Undo', async () => {
      await _inTurn(`/${id}/remove`, { items: p.added });
      _touched(id);
      _changed();
    });
  }

  /** What plays and what comes next, from Up next (player.js). */
  function save(trackIds) {
    const day = new Date().toLocaleDateString(undefined, { weekday: 'long', day: 'numeric', month: 'long' });
    make({ track_ids: trackIds }, 'Save as a playlist', `What plays and what comes next: ${inIt(trackIds.length, trackIds.filter(Podcasts.isOne).length)}`, day);
  }

  // ── the buttons of a track, in any list ──────────────────

  const _three = id => `<button class="track-action track-wide" data-on-click="queueTracks([${id}], 'next')" title="Play next"><i class="bi bi-arrow-return-right"></i></button>
      <button class="track-action track-wide" data-on-click="queueTracks([${id}], 'end')" title="Add to queue"><i class="bi bi-plus-lg"></i></button>
      <button class="track-action track-wide" data-on-click="Playlists.addTrack(${id}, this)" title="Add to a playlist"><i class="bi ${ICON}"></i></button>`;
  const _dots = (id, cls, icon, says = '') => `<button class="track-action ${cls}" data-says="${esc(says)}" data-on-click="Playlists.trackMenu(this, ${id})" title="More" aria-label="More" aria-haspopup="menu" aria-expanded="false"><i class="bi ${icon}"></i></button>`;

  /** Play next, Add to queue, Add to a playlist; on a phone one button with these three. */
  const trackButtons = id => `${_three(id)}
      ${_dots(id, 'track-menu', 'bi-three-dots')}`;

  /** The same in an album's list: the dots for a finger and in the drawer. `says`: a line under the title in their menu. */
  const lineButtons = (id, says) => `${_three(id)}
      ${_dots(id, 'track-dots', 'bi-three-dots-vertical', says)}`;

  const forAdding = run => [{ name: 'Add to a playlist', icon: ICON, run }];

  /** The whole title is at its top: a line shows two lines of it at most, and some are a tracklist. */
  function trackMenu(el, id) {
    const row = el.closest('[data-track-id]'), title = row?.querySelector('[data-act="row"]')?.textContent, album = Number(row?.dataset.album);
    PopMenu.toggle(el, `track:${id}`, () => [
      ...(title ? [{ head: title, says: el.dataset.says }] : []),
      { name: 'Play next', icon: 'bi-arrow-return-right', run: () => queueTracks([id], 'next') },
      { name: 'Add to queue', icon: 'bi-plus-lg', run: () => queueTracks([id], 'end') },
      ...forAdding(() => addTrack(id, el)),
      ...(album ? [{ name: 'Go to the album', icon: 'bi-vinyl', run: () => showAlbum(album, id) }] : []),  // not on the album's own page
    ]);
  }

  function setSortBy(value) {
    sort = value;
    localStorage.setItem('wp.playlistSort', value);
  }

  /** Another person listens here now (profiles.js): their own ones. */
  function again() {
    if (drag) _drop(false);
    person++;
    seq++;
    opened++;
    lists = deleted = null;
    askedAt = 0;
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
    draw, open, close, show, play, queue, rename, remove, removeGone, make, typed, named, yes, bringBack, purge, addTrack, addAlbum, addEpisode, addTo, addToNew, save,
    nameOf: id => (page?.id === id ? page : lists && lists.playlists?.find(p => p.id === id))?.name || '',
    trackButtons, lineButtons, trackMenu, forAdding, mark, liked, placesChanged, episodeHere, linesAgain, again, setSort: setSortBy, SORTS, sort: () => sort,
  };
})();

Acts.of('Playlists', Playlists, 'addTo addToNew addTrack bringBack close make named open play purge queue remove removeGone rename trackMenu typed yes');
