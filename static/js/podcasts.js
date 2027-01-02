// ─────────────────────────────────────────────────────────────────
//  PODCASTS (server/podcasts.py): each person's own. The Library's Podcasts tab, a podcast's page (#podcast/<id>), "Add a podcast" from a
//  link, and what an episode is while it plays: 10 seconds back and forward (jumps.js) instead of previous and next (body.plays-episode, styles.css),
//  the time that is left, its notes instead of an album. Titles and notes are a stranger's words: always through esc().
//  Outside no podcast can be added: that makes the server go to an address (server/door.py).
// ─────────────────────────────────────────────────────────────────

/** What plays, or a line of the queue: an episode of a podcast, not a track of the library. */
const isEpisode = t => t?.kind === 'episode';
/** What to show of a title: an episode's without what all of its podcast's titles begin with (server/podcasttitles.py). */
const shownTitle = t => t?.short_title || t?.title || '';

/** The same in a list where the podcast's name stands beside it: without that name and the number after it, when words are left ("Night Drive 211: Rain" is
 *  "Rain"). Rules of every client: shared/cases/podcasts.json, `beside`. */
function titleBeside(t) {
  const title = t.title || '', name = t.artist || '';
  if (name && title.slice(0, name.length).toLowerCase() === name.toLowerCase()) {
    const rest = title.slice(name.length).match(/^(?:\s+[#([]?(?!(?:19|20)\d\d\b)\d+[)\]]?)?(?:\s*[:|\u00b7\u2022]\s+|\s+[-\u2013\u2014/]\s+)(.*\p{L}.*)$/u);
    if (rest) return rest[1];
  }
  return shownTitle(t);
}

/** Somebody's podcasts: the one with the newest episode first. As the server sends them, by name, where two are the same or have none.
 *  Rules of every client: shared/cases/podcasts.json, `order`. */
const byNewest = list => [...list].sort((a, b) => (b.latest || 0) - (a.latest || 0));

/** "2 h 40", "38 min": how long an episode is, or what is left of it. */
function fmtHours(sec) {
  const min = Math.max(1, Math.round((sec || 0) / 60)), h = Math.floor(min / 60);
  return !h ? `${min} min` : min % 60 ? `${h} h ${String(min % 60).padStart(2, '0')}` : `${h} h`;
}

/** "MP3 128 kbit/s": what an episode's file is, as far as the server knows it (server/episodeformat.py); '' until then. */
function fmtSound(t) {
  const name = { mp3: 'MP3', aac: 'AAC', flac: 'FLAC', alac: 'ALAC', opus: 'Opus', vorbis: 'Ogg Vorbis' }[t?.codec] || (t?.codec || '').toUpperCase();
  return name && t.bitrate ? `${name} ${t.bitrate} kbit/s` : name;
}

const Podcasts = (() => {
  const $ = id => document.getElementById(id);
  const AGAIN_AFTER = 2000;  // ms: the tab drawn again sooner (somebody types in the search) does not ask the server
  const CHECK_AFTER = 60000; // ms: new episodes are looked for at the publishers no more often than this
  const PATIENCE = 60000;    // ms: a publisher may be slow
  const PAUSE = 700;         // ms without a key: the link is finished
  const ICON = 'bi-mic';

  let on = null;        // whether there are podcasts here (Settings > Experimental); null: the server has not said yet
  let changes = 0;      // how often it was changed in this page: a status asked before that is out of date
  let mine = null;      // GET /api/podcasts; null: not asked yet, false: it could not be had
  let askedAt = 0;
  let checkedAt = 0;
  let seq = 0;          // an answer that is late, or about somebody else, is not shown
  let page = null;      // the podcast whose page is open, with the episodes that are here
  let onlyNew = false;  // which episodes its page shows
  let choice = false;   // which were tapped last: shown once they are here
  let opened = 0;
  let fromApp = false;  // its page was opened from inside the app: Back goes back in history
  let more = null;      // the observer of the end of the list
  let loading = false;
  let finding = null;   // the dialog: { link, found }, what is looked at or was found
  let looks = 0;
  let typing = null;
  let drawn = '';       // the answer that its page shows, with what played then; '': the page has moved on since
  let asking = 0;       // the `seq` of a load that is on its way
  let person = 0;       // one more with each change of who listens
  let was = '';         // what played, and whether, at the last state
  let begunAt = 0;      // when that changed
  let replayAsked = 0;
  let later = null;
  let likedOn = false;  // the tab shows the liked episodes only
  let liked = null;     // those: { total, items }; null: not asked yet, false: they could not be had
  let likedAsked = 0;   // as `seq`, for those
  let likedBusy = false;
  let likedAt = 0;      // when they were read; 0: out of date
  const said = new Map();  // an episode's number -> { on, at }: likes that this page knows of. An answer asked for before that does not undo one
  const notes = new Map();  // an episode's number -> its notes, asked once

  const plural = (n, one) => `${n.toLocaleString()} ${one}${n === 1 ? '' : 's'}`;
  const place = id => `#podcast/${id}`;
  const cover = (p, cls = 'w-full h-full object-cover', size = 300) =>
    p.art_hash ? `<img alt="" src="${esc(artUrl(p, size))}" class="${cls}">` : `<i class="bi ${ICON}"></i>`;

  /** "Dec 5", with the year when it is another one. */
  function day(seconds) {
    if (!seconds) return '';
    const d = new Date(seconds * 1000);
    return d.toLocaleDateString(undefined, { month: 'short', day: 'numeric', ...(d.getFullYear() === new Date().getFullYear() ? {} : { year: 'numeric' }) });
  }

  /** The server's answer; when it says no, `said` or a line at the bottom tells why. null: nothing was done. */
  async function _post(path, body = {}, said = null) {
    const who = person;
    let why;
    try {
      const r = await fetch(`/api/podcasts/${path}`, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(body), signal: AbortSignal.timeout?.(PATIENCE) });
      const answer = await r.json().catch(() => ({}));
      if (who !== person) return null;
      if (r.ok) return answer;
      why = answer.error && answer.error !== 'not found' ? answer.error[0].toUpperCase() + answer.error.slice(1) : failureText({ status: r.status }, 'It is not there any more');
    } catch (e) {
      why = failureText(e);
    }
    if (who === person) (said || (text => toast(text, 'error')))(why);
    return null;
  }

  // ── an episode: what every place says of it ──────────────

  const isOne = id => id >= 1e11 && id < 1e12;  // the number of an episode: a track's is far below (server/podcasts.py), one of another server above
  const isOn = id => playerState?.track?.id === id && isEpisode(playerState.track);
  const plays = id => isOn(id) && !!playerState.playing;
  const begun = e => e.position > 0 && !e.played;
  const left = e => Math.max(0, e.duration - e.position);
  const leftText = e => (e.duration ? `${fmtHours(left(e))} left` : 'Begun');
  const bar = e => `<span class="pod-bar" aria-hidden="true"><span style="width:${e.duration ? Math.min(100, (e.position / e.duration) * 100).toFixed(1) : 0}%"></span></span>`;

  /** What a list with other things says of one: the name of its podcast (HTML), its date, what is left. Where it is too narrow, the name is cut, never the rest. */
  const beside = (name, e, more = '') => {
    const date = day(e.published), dot = there => (there ? ' · ' : '');
    const rest = `${date ? dot(name) + esc(date) : ''}${more ? `<span class="pod-left">${dot(name || date)}${esc(more)}</span>` : ''}`;
    return `<span class="pod-beside">${name ? `<span class="pod-from">${name}</span>` : ''}${rest ? `<span class="pod-when">${rest}</span>` : ''}</span>`;
  };

  /** A row, with its length before the heart as on a track. Among the liked ones (`from`: the name of its podcast) it has its podcast's cover too, and the
   *  length stands with the date: there is less room. */
  function _lineHtml(e, from = '') {
    const long = e.duration ? fmtHours(e.duration) : '';
    const time = begun(e) ? leftText(e) : from ? long : '';
    return `
      <div class="pod-line${from ? ' pod-liked' : ''}${e.played ? ' played' : ''}${isOn(e.id) ? ' current' : ''}" data-episode="${e.id}">
        ${from ? `<span class="pod-cover pod-line-cover" aria-hidden="true">${cover(e)}</span>` : ''}<div class="min-w-0">
          <p class="pod-title-row">${e.new ? '<span class="pod-dot" role="img" aria-label="New"></span>' : ''}<span ${rowKey(`${shownTitle(e)}${e.new ? ', new' : ''}`)} class="pod-title" title="${esc(e.title)}">${esc(shownTitle(e))}</span></p>
          <p class="pod-says">${isOn(e.id) ? `<i class="bi ${plays(e.id) ? 'bi-volume-up-fill' : 'bi-pause-fill'}" aria-hidden="true"></i>` : e.played ? '<i class="bi bi-check-lg" aria-hidden="true"></i>' : ''}${e.played ? '<span class="sr-only">Played, </span>' : ''}${beside(esc(from), e, time)}${e.bookmarks ? `<span class="pod-marks" role="img" aria-label="${plural(e.bookmarks, 'bookmark')}"><i class="bi bi-bookmark-fill"></i>${e.bookmarks.toLocaleString()}</span>` : ''}</p>
          ${begun(e) ? bar(e) : ''}
        </div>
        <span class="pod-end">${long && !from ? `<span class="pod-length tabular-nums"><span class="sr-only">Length </span>${long}</span>` : ''}${heartButton('episode', e.id, e.liked, 'text-lg', shownTitle(e))}<button class="track-action pod-more" title="More" aria-label="More about ${esc(shownTitle(e))}" aria-haspopup="menu" aria-expanded="false"><i class="bi bi-three-dots"></i></button></span>
      </div>`;
  }

  function _menu(el, e) {
    PopMenu.toggle(el, `episode:${e.id}`, () => [
      ...(e.gone ? [] : [  // its podcast has it no longer: nothing can put it anywhere
        { name: 'Play next', icon: 'bi-arrow-return-right', run: () => queueTracks([e.id], 'next') },
        { name: 'Add to queue', icon: 'bi-plus-lg', run: () => queueTracks([e.id], 'end') },
        ...Playlists.forAdding(() => Playlists.addEpisode(e, e.podcast_title || page?.title || '')),
      ]),
      ...(currentView !== 'podcast' && follows(e.podcast) ? [{ name: 'Go to the podcast', icon: ICON, run: () => open(e.podcast, e.id) }] : []),
      ...(begun(e) || e.played ? [{ name: 'Play from the start', icon: 'bi-skip-backward', run: () => play(e.id, true) }] : []),
      { name: e.played ? 'Mark as not played' : 'Mark as played', icon: e.played ? 'bi-circle' : 'bi-check-lg', run: () => mark(e, !e.played) },
      { name: 'About this episode', icon: 'bi-info-circle', run: () => about(e) },
    ]);
  }

  /** A tap on an episode: it plays from where this person stopped, or pauses and goes on when it is on already. */
  function play(id, fromStart = false) {
    if (isOn(id) && !fromStart) return togglePlay();
    return playerCommand('play', { episode: id, ...(fromStart ? { from_start: true } : {}) });
  }

  async function mark(e, played) {
    const now = await _post(`episodes/${e.id}`, { played });
    if (!now) return;
    Object.assign(e, { played: now.played, position: now.position, new: now.new });
    _redraw();
    _readAgain();
  }

  /** Every place that holds an episode: its page, the liked ones, the one to go on with. */
  const _known = id => [...(page?.items || []), ...(liked?.items || []), mine?.go_on].filter(e => e?.id === id);

  /** An episode was liked, or no longer, here or elsewhere (album.js showLike, which fills or empties the hearts that are shown). */
  function showLiked(id, on) {
    said.set(id, { on, at: Date.now() });
    for (const e of _known(id)) e.liked = on;
    drawn = '';
  }

  /** An episode has so many bookmarks now (bookmarks.js). */
  function marksChanged(id, n) {
    const here = _known(id).filter(e => e.bookmarks !== n);
    for (const e of here) e.bookmarks = n;
    if (here.length) _redraw();
  }

  /** What was asked for at `at` may be from before a like. */
  function _asLiked(items, at) {
    for (const e of items) if (e && said.get(e.id)?.at >= at) e.liked = said.get(e.id).on;
    return items;
  }

  // ── the tab ──────────────────────────────────────────────

  const _onTab = () => browseMode === 'podcasts' && currentView === 'library';
  const adding = (cls, words = 'Add a podcast') => (OUTSIDE ? '' : `<button data-home class="${cls}" data-on-click="Podcasts.add()"><i class="bi bi-plus-lg"></i> ${words}</button>`);

  function _cardHtml(p) {
    const news = p.new ? `<span class="pod-dot" aria-hidden="true"></span>${p.new.toLocaleString()} new` : p.trouble ? 'Not answering' : esc(day(p.latest));
    return `
      <button class="browse-card group" data-podcast="${p.id}" data-on-click="Podcasts.open(${p.id})">
        <span class="browse-mosaic pod-cover">${cover(p)}</span>
        <h3 class="font-headline font-bold text-sm leading-tight text-on-surface truncate mt-3 w-full">${esc(p.title)}</h3>
        <p class="font-body text-xs text-on-surface-v truncate mt-1 w-full">${esc(p.author)}</p>
        <p class="pod-news">${news}</p>
      </button>`;
  }

  function _goOnHtml(e, p = mine.podcasts.find(x => x.id === e.podcast) || {}) {
    return `
        <div class="pod-go-on" data-episode="${e.id}">
          <button class="pod-cover pod-go-on-cover" data-on-click="Podcasts.open(${e.podcast})" aria-label="${esc(p.title || 'The podcast')}">${cover(p)}</button>
          <div class="min-w-0 flex-1">
            <p class="text-on-surface font-medium truncate" data-slide>${esc(shownTitle(e))}</p>
            <p class="pod-says">${beside(p.title ? link({ podcast: e.podcast, id: e.id, album: p.title }, !!p.id) : '', e, leftText(e))}</p>
            ${bar(e)}
          </div>
          <button class="np-btn np-btn-main pod-play" data-on-click="Podcasts.play(${e.id})" aria-label="${plays(e.id) ? 'Pause' : 'Go on with'} ${esc(shownTitle(e))}"><i class="bi ${plays(e.id) ? 'bi-pause-fill' : 'bi-play-fill'} text-2xl"></i></button>
        </div>`;
  }

  /** The tab, in the Library's body (browse.js). */
  const draw = () => _keep($('browse-body'), _wholeTab);

  function _wholeTab() {
    const box = $('browse-body');
    $('podcast-add-wide').classList.toggle('md:inline-flex', !!mine?.podcasts.length);  // beside the search, where there is room for it
    if (Date.now() - askedAt > AGAIN_AFTER) load();
    if (!mine) {
      box.innerHTML = mine === null ? '<div class="text-center py-8"><div class="inline-block w-6 h-6 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></div></div>'
        : moreFailedHtml('Podcasts.load()', 'The podcasts');
      return;
    }
    if (!mine.podcasts.length) {
      box.innerHTML = `<div class="text-center py-16"><i class="bi ${ICON} text-5xl text-outline block mb-5"></i>
        <h4 class="text-on-surface font-medium text-lg">No podcasts yet</h4>
        <p class="text-sm text-on-surface-v mt-2 mb-6">${OUTSIDE ? 'They are added at home, and play here too.' : 'Paste the link of one, and its episodes play here.'}</p>
        ${adding('btn-primary-new')}</div>`;
      return;
    }
    const q = foldText(_filterText());
    if (likedOn) _likedTab(box, q);
    else if (YourBookmarks.shows()) box.innerHTML = `${_chipHtml()}${YourBookmarks.allHtml(q)}`;
    else _ownTab(box, q);
    YourBookmarks.drawn(q);
  }

  function _ownTab(box, q) {
    const list = byNewest(mine.podcasts).filter(p => !q || foldText(`${p.title} ${p.author}`).includes(q));
    box.innerHTML = `${_chipHtml()}${mine.go_on && !q ? `<section class="mb-10 max-w-2xl" aria-label="Go on"><h3 class="pod-heading">Go on</h3>${_goOnHtml(mine.go_on)}</section>` : ''}
      <div class="flex items-center justify-between gap-3 mb-5"><h3 class="pod-heading !mb-0">Your podcasts</h3>${adding('btn-ghost-new md:!hidden', 'Add')}</div>
      ${list.length ? `<div class="${_CARD_GRID}">${list.map(_cardHtml).join('')}</div>` : '<p class="text-sm text-outline">Nothing matches.</p>'}${q ? '' : YourBookmarks.sectionHtml()}`;
  }

  const _chipHtml = () => `<div class="pod-which pod-which-tab"><button class="filter-chip ${likedOn ? 'active' : ''}" aria-pressed="${likedOn}" data-on-click="Podcasts.toggleLiked()"><i class="bi ${likedOn ? 'bi-heart-fill' : 'bi-heart'}" aria-hidden="true"></i>Liked</button>${YourBookmarks.pillHtml()}</div>`;

  /** The liked episodes of all podcasts, the last liked first, in place of what else the tab shows. */
  function _likedTab(box, q) {
    if (!likedBusy && Date.now() - likedAt > AGAIN_AFTER) loadLiked();
    const list = (liked?.items || []).filter(e => !q || foldText(`${e.title} ${e.podcast_title}`).includes(q));
    const rows = liked === null ? '<div class="text-center py-8"><div class="inline-block w-6 h-6 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></div></div>'
      : !liked ? moreFailedHtml('Podcasts.loadLiked()', 'The liked episodes')
      : list.length ? `<div data-rows>${list.map(e => _lineHtml(e, e.podcast_title)).join('')}</div>`
      : `<p class="text-sm text-outline">${liked.items.length ? 'Nothing matches.' : 'No liked episode yet: tap the heart of one.'}</p>`;
    box.innerHTML = `${_chipHtml()}<h3 class="pod-heading">Liked episodes${liked?.total ? ` <span class="pod-count">${liked.total.toLocaleString()}</span>` : ''}</h3>${rows}`;
  }

  function toggleLiked() {
    likedOn = !likedOn;
    YourBookmarks.leave();
    likedAt = 0;
    draw();
  }

  async function loadLiked() {
    const my = ++likedAsked;
    likedBusy = true;
    let now = null;
    try {
      for (let start = 0, next; !next || (next.more && next.items.length && my === likedAsked); start += next.items.length) {
        next = await apiGet(`/api/podcasts/liked?start=${start}`);
        const here = new Set(now?.items.map(e => e.id));
        now = { ...next, items: [...(now?.items || []), ...next.items.filter(e => !here.has(e.id))] };
      }
    } catch (e) { now = null; }
    if (my !== likedAsked) return;
    likedBusy = false;
    likedAt = Date.now();
    liked = now || liked || false;
    if (_onTab() && likedOn) draw();
  }

  /** A like was saved, here or elsewhere (library.js onLikesChanged): the list is read again, now or when it is shown next. */
  function likesChanged() {
    likedAsked++;
    likedBusy = false;
    likedAt = 0;
    if (_onTab() && likedOn) loadLiked();
  }

  async function load() {
    askedAt = Date.now();
    const my = asking = ++seq, began = Date.now();
    const now = await apiGet('/api/podcasts').catch(() => null);
    if (my !== seq) return;
    asking = 0;
    const before = JSON.stringify(mine);
    if (now) _asLiked([now.go_on], began);
    mine = now || mine || false;
    askedAt = Date.now();
    if (JSON.stringify(mine) !== before) {
      if (_onTab()) draw();
      else if (currentView === 'podcast' && page) _drawPlay();  // what one goes on with
    }
    if (_onTab()) _check();
  }

  /** The tab is looked at: are there new episodes? The server asks the publishers, and has the answers a little later. */
  async function _check() {
    if (OUTSIDE || document.hidden || !mine?.podcasts.length || Date.now() - checkedAt < CHECK_AFTER) return;
    checkedAt = Date.now();
    try {
      await apiPost('/api/podcasts/check');
    } catch (e) { return; }  // nobody asked for it
    for (const ms of [3000, 10000]) setTimeout(() => { if (_onTab()) load(); }, ms);
  }

  /** What is shown may be old: read again, quietly. */
  function _readAgain() {
    askedAt = likedAt = 0;
    YourBookmarks.stale();
    if (_onTab() && likedOn) loadLiked();
    if (_onTab() || (currentView === 'podcast' && page)) load();
    if (currentView === 'podcast' && page) _read(page.id, true);
    Playlists.placesChanged();
    queuePlacesChanged();
  }

  // ── its page ─────────────────────────────────────────────

  let aim = null;  // the episode its page is opened for

  function open(id, episode = null) {
    aim = episode && { podcast: id, episode };
    if (location.hash === place(id)) return _toAim();
    fromApp = true;
    location.hash = place(id);  // routeFromHash calls show()
  }

  function close() {
    if (fromApp) {
      fromApp = false;
      history.back();
    } else location.hash = '#library/podcasts';
  }

  async function show(id) {
    if (location.hash !== place(id)) history.replaceState(null, '', place(id));  // startup may have set #library
    const same = page?.id === id, from = currentView;
    if (aim?.podcast !== id) aim = null;
    if (!same) {
      page = null;
      onlyNew = choice = false;
      $('podcast-body').innerHTML = '';
    }
    navigateTo('podcast');
    window.scrollTo(0, same && from !== 'podcast' ? _viewScroll.podcast || 0 : 0);
    if (await _read(id, same) && !same) Keys.goTo($('podcast-body').querySelector('.album-back'));
  }

  /** Brings the episode in sight that the page was opened for: more of the list is read until it is there. */
  async function _toAim() {
    const to = aim, here = () => currentView === 'podcast' && page?.id === to.podcast;
    aim = null;
    if (!to || !here()) return;
    const line = () => $('podcast-lines').querySelector(`[data-episode="${Number(to.episode)}"]`);
    if (!line() && onlyNew) await filter(false);
    const y = window.scrollY;
    for (let n = 0; n < 40 && here() && !line() && page.more; n++) {
      const had = page.items.length, waits = loading;
      await (waits ? new Promise(done => setTimeout(done, 100)) : rest());
      if (!waits && here() && page.items.length === had) return;  // no answer: a tap there asks again
    }
    if (here() && Math.abs(window.scrollY - y) < 4) line()?.scrollIntoView({ block: 'center', behavior: 'instant' });  // not under somebody who scrolls already
  }

  const _url = (id, start, only) => `/api/podcasts/${id}?start=${start}${only ? '&new=1' : ''}`;

  /** The podcast from the server, as many of its episodes as are shown, or its first ones (`first`). `quiet`: a page that is there stays when
   *  it cannot be had. True when the page shows it; null when something else was asked for meanwhile. */
  async function _read(id, quiet = false, first = false) {
    const my = ++opened, only = choice, wanted = quiet && !first && page ? page.items.length : 0, began = Date.now();
    let p;
    try {
      p = await apiGet(_url(id, 0, only));
      while (p.more && p.items.length < wanted) {
        const next = await apiGet(_url(id, p.items.length, only));
        p = { ...next, items: [...p.items, ...next.items] };
      }
    } catch (e) {
      if (my !== opened || currentView !== 'podcast') return null;
      if (quiet && e.status !== 404) {
        choice = onlyNew;  // what is there stays
        _toAim();
        return false;
      }
      toast(failureText(e, 'This podcast is not there any more'), 'error');
      page = null;
      location.hash = '#library/podcasts';
      return null;
    }
    if (my !== opened || currentView !== 'podcast') return null;
    _asLiked(p.items, began);
    const answer = JSON.stringify([only, was, p]);
    if (quiet && page && answer === drawn) {
      _toAim();
      return true;
    }
    page = p;
    onlyNew = only;
    _drawPage();
    drawn = answer;
    _toAim();
    return true;
  }

  /** What its large button plays: the episode begun last, else the newest one that is not played. */
  function _next() {
    const on = page.items.find(e => isOn(e.id));
    const last = mine?.go_on?.podcast === page.id ? page.items.find(e => e.id === mine.go_on.id) || mine.go_on : null;  // it may be played by now
    return on || (last && begun(last) ? last : null) || page.items.find(begun) || page.items.find(e => !e.played) || page.items[0];
  }

  function _playHtml() {
    const e = _next();
    if (!e) return '';
    const words = plays(e.id) ? 'Pause' : begun(e) || isOn(e.id) ? `Go on · ${leftText(e)}` : e.played ? 'Play the newest again' : e === page.items[0] ? 'Play the newest' : `Play ${shownTitle(e)}`;
    return `<button class="btn-primary-new pod-go" data-on-click="Podcasts.play(${e.id})" title="${esc(e.title)}"><i class="bi ${plays(e.id) ? 'bi-pause-fill' : 'bi-play-fill'} text-lg"></i> <span class="truncate">${esc(words)}</span></button>`;
  }

  /** Draws a part of the page again: the button that had the focus has it again. (A list alone: Keys.keep.) */
  function _keep(box, again) {
    const at = box.contains(document.activeElement) ? document.activeElement : null, seen = at?.matches(':focus-visible');
    const line = el => el.closest('.pod-line')?.dataset.episode || el.closest('.mark-line')?.dataset.mark;
    const lines = () => [...box.querySelectorAll('.mark-line [data-act="row"]')], place = at ? lines().findIndex(x => line(x) === line(at)) : -1;
    again();
    if (!at || at.isConnected) return;
    const like = [...box.querySelectorAll('button, [tabindex="0"]')].filter(el => el.className === at.className && line(el) === line(at));
    (like.find(el => el.getAttribute('data-on-click') === at.getAttribute('data-on-click')) || like[0] || (place >= 0 && (lines()[place] || lines().at(-1))) || (line(at) && box.querySelector('[data-act="row"]')))?.focus({ preventScroll: true, focusVisible: seen });
  }

  const _drawPlay = () => _keep($('podcast-play'), () => { $('podcast-play').innerHTML = _playHtml(); });
  const _drawPage = () => _keep($('podcast-body'), _wholePage);

  function _wholePage() {
    const p = page, body = $('podcast-body');
    const y = window.scrollY;
    body.innerHTML = `
      <div class="mb-6 flex items-center justify-between"><button class="album-back" data-on-click="Podcasts.close()" title="Back (Esc)"><i class="bi bi-arrow-left text-lg"></i> Back</button>
        <button class="detail-overlay-btn" data-on-click="Podcasts.menu(this)" title="More" aria-label="More about ${esc(p.title)}" aria-haspopup="menu" aria-expanded="false"><i class="bi bi-three-dots"></i></button></div>
      <div class="pod-page">
        <div class="pod-head">
          <div class="album-cover pod-cover">${cover(p, 'w-full h-full object-cover', 800)}</div>
          <div class="pod-names min-w-0">
            <h3 class="font-headline font-bold text-2xl @xl:text-3xl text-on-surface tracking-tight leading-tight line-clamp-3 break-words" data-page-name>${esc(p.title)}</h3>
            <p class="text-on-surface mt-1 line-clamp-2">${esc(p.author)}</p>
            <p class="text-sm text-on-surface-v mt-1">${esc([plural(p.episodes, 'episode'), p.host].filter(Boolean).join(' · '))}</p>
          </div>
          <div class="pod-do" id="podcast-play">${_playHtml()}</div>
          ${p.trouble ? '<p class="pod-trouble" role="note"><i class="bi bi-exclamation-circle"></i> Its publisher does not answer at the moment. New episodes come once it does.</p>' : ''}
          ${p.about ? `<p class="pod-about">${esc(p.about)}</p>` : ''}
        </div>
        <div class="min-w-0">
          <div class="pod-which" role="group" aria-label="Which episodes">
            <button class="filter-chip ${onlyNew ? '' : 'active'}" aria-pressed="${!onlyNew}" data-on-click="Podcasts.filter(false)">All</button>
            <button class="filter-chip ${onlyNew ? 'active' : ''}" aria-pressed="${onlyNew}" data-on-click="Podcasts.filter(true)">New${p.new ? ` ${p.new.toLocaleString()}` : ''}</button>
          </div>
          <div id="podcast-lines" data-rows>${p.items.map(e => _lineHtml(e)).join('') || `<p class="text-sm text-outline py-6">${onlyNew ? 'Nothing new.' : 'No episodes.'}</p>`}</div>
          <div id="podcast-more" class="min-h-12"></div>
        </div>
      </div>`;
    window.scrollTo(0, y);
    _watchEnd();
  }

  /** The next episodes come before the end of the list is seen. */
  function _watchEnd() {
    more?.disconnect();
    if (!page?.more) return;
    more = new IntersectionObserver(es => { if (es.some(e => e.isIntersecting)) rest(); }, { rootMargin: '1200px' });
    more.observe($('podcast-more'));
  }

  async function rest() {
    const p = page;
    if (loading || !p?.more) return;
    loading = true;
    more?.disconnect();
    const my = opened, began = Date.now();
    let next = null;
    try { next = await apiGet(_url(p.id, p.items.length, onlyNew)); } catch (e) { /* a tap asks again */ }
    loading = false;
    if (page !== p || my !== opened) return _watchEnd();
    if (!next) { $('podcast-more').innerHTML = moreFailedHtml('Podcasts.rest()'); return; }
    $('podcast-more').innerHTML = '';
    const here = new Set(p.items.map(e => e.id)), new_ = _asLiked(next.items, began).filter(e => !here.has(e.id));  // one that came out meanwhile moves the others on
    drawn = '';
    p.items.push(...new_);
    p.more = next.more;
    $('podcast-lines').insertAdjacentHTML('beforeend', new_.map(e => _lineHtml(e)).join(''));
    _watchEnd();
  }

  async function filter(on) {
    if (on === choice || !page) return;
    choice = on;
    const shown = await _read(page.id, true, true);
    if (shown === null) return;
    if (!shown) toast('This did not work. Try again.', 'error');
    $('podcast-body').querySelector('.filter-chip.active')?.focus({ preventScroll: true });
  }

  /** The ... of its page. */
  function menu(el) {
    const p = page;
    PopMenu.toggle(el, `podcast:${p.id}`, () => [
      { name: 'About this podcast', icon: 'bi-info-circle', run: () => aboutIt(p) },
      { line: true },
      { name: 'Stop following', icon: 'bi-x-circle', run: leave },
    ]);
  }

  function aboutIt(p) {
    $('episode-title').textContent = p.title;
    $('episode-sub').textContent = [p.author, p.host].filter(Boolean).join(' · ');
    $('episode-body').innerHTML = `<div class="about-text"><p class="pod-notes">${esc(p.about || 'Its publisher says nothing about it.')}</p></div>`;
    AppModal.show('episode-about');
  }

  async function leave() {
    const p = page;
    if (!await _post(`${p.id}/remove`)) return;
    askedAt = 0;
    if (page?.id === p.id && currentView === 'podcast') {
      page = null;
      fromApp = false;
      location.replace('#library/podcasts');  // Back does not lead to a page that is gone
    } else _readAgain();
    Toasts.show({ text: `${p.title} is no longer followed`, kind: 'done', key: 'podcast', action: ['Undo', async () => {
      await _post(`${p.id}/restore`);
      _readAgain();
    }] });
  }

  // ── add one ──────────────────────────────────────────────

  function add() {
    looks++;
    finding = null;
    clearTimeout(typing);
    $('podcast-link').value = '';
    _found();
    AppModal.show('podcast-add');
    setTimeout(() => $('podcast-link').focus(), 50);
  }

  /** What the dialog shows under the link: nothing yet, that it is looked at, why there is none, or what was found. */
  function _found({ busy = false, why = '' } = {}) {
    const f = finding?.found;
    $('podcast-found').innerHTML = busy ? '<span class="inline-block w-5 h-5 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></span> <span class="text-sm text-on-surface-v">Looking…</span>'
      : why ? `<p class="text-sm text-danger">${esc(why)}</p>`
      : f ? `<span class="pod-cover pod-found-cover">${cover(f)}</span>
        <span class="min-w-0"><span class="block text-on-surface font-medium line-clamp-2">${esc(f.title)}</span>
          <span class="block text-sm text-on-surface-v truncate">${esc([f.author, plural(f.episodes, 'episode')].filter(Boolean).join(' · '))}</span></span>` : '';
    $('podcast-add-yes').disabled = busy;
    Locked.set($('podcast-add-yes'), f || why || busy ? '' : /\S\.\S/.test($('podcast-link').value) ? 'The podcast at this link is looked up in a moment.' : 'Paste the link of a podcast first.');  // the same link can be tried once more
    $('podcast-add-yes').textContent = why ? 'Try again' : 'Add';
  }

  function typed() {
    clearTimeout(typing);
    const link = $('podcast-link').value.trim();
    if (finding?.link === link) return;
    looks++;  // what was asked for is not wanted any more
    finding = null;
    _found();
    if (/\S\.\S/.test(link)) typing = setTimeout(look, PAUSE);
  }

  async function look() {
    clearTimeout(typing);
    const link = $('podcast-link').value.trim();
    if (!link || (finding?.link === link && (finding.found || finding.busy))) return;
    const my = ++looks;
    finding = { link, busy: true };
    _found({ busy: true });
    const found = await _post('look', { link }, why => { if (my === looks) { finding = { link }; _found({ why: /^No podcast was found/.test(why) ? 'No podcast found at this link.' : why }); } });
    if (my !== looks || !found) return;
    finding = { link, found };
    _found();
  }

  /** The dialog's button, or Enter: what was found is added; nothing was found yet: it is looked for. */
  async function yes() {
    const f = finding?.found, my = looks;
    if (!f) return look();
    $('podcast-add-yes').disabled = true;
    const p = await _post('add', { found: f.found }, why => { if (my === looks) { finding = { link: finding.link }; _found({ why }); } });
    if (!p) return;
    askedAt = 0;
    if (my === looks) AppModal.hide('podcast-add');
    if (_onTab()) load();
    setTimeout(() => { if (_onTab()) load(); }, 3000);  // its picture
    toast(`${p.title} is added`, 'success');
  }

  // ── what an episode says: its notes ──────────────────────

  /** One with its notes and links, asked once. It fails for whoever does not follow the podcast. */
  function withNotes(id) {
    if (!notes.has(id)) {
      const asked = apiGet(`/api/podcasts/episodes/${id}`);
      asked.catch(() => notes.delete(id));
      notes.set(id, asked);
      if (notes.size > 30) notes.delete(notes.keys().next().value);
    }
    return notes.get(id);
  }

  /** Plain words, and where each link really leads. */
  function notesHtml(e) {
    const text = e.notes.split(/\n{2,}/).filter(t => t.trim()).map(t => `<p class="pod-notes">${esc(t.trim())}</p>`).join('');
    const links = e.links.filter(l => /^https?:\/\//i.test(l.url)).map(l => `<li><a class="about-link" href="${esc(l.url)}" target="_blank" rel="noopener noreferrer">${esc(l.host)}</a></li>`).join('');
    return `<div class="about-text">${text || '<p>Its publisher says nothing about it.</p>'}</div>${links ? `<ul class="pod-links">${links}</ul>` : ''}`;
  }

  async function about(e) {
    $('episode-title').textContent = e.title;
    $('episode-sub').innerHTML = [[day(e.published), e.duration ? fmtHours(e.duration) : ''].filter(Boolean).join(' · '), fmtSound(e)].filter(Boolean).map(esc).join('<br>');
    $('episode-body').innerHTML = '';
    AppModal.show('episode-about');
    let html;
    try { html = notesHtml(await withNotes(e.id)); } catch (err) { html = `<p class="text-sm text-danger">${esc(failureText(err, 'It is not there any more'))}</p>`; }
    if ($('episode-title').textContent === e.title) $('episode-body').innerHTML = html;
  }

  const follows = id => !!mine && mine.podcasts.some(p => p.id === id);

  /** The name of an episode's podcast: a link for whoever follows it. */
  function link(t, sure = follows(t.podcast), line = false) {
    return sure ? `<a class="wx-link${line ? ' by-mouse' : ''}" href="${place(t.podcast)}" data-of-podcast="${t.podcast}" data-episode-in="${t.id}" title="All episodes of ${esc(t.album)}">${esc(t.album)}</a>` : esc(t.album);
  }

  /** The drawer's Album tab while an episode plays. */
  async function inDrawer(el, t) {
    const html = body => `
      <div class="flex items-center gap-4 pt-4 pb-3">
        <div class="pod-cover w-20 h-20 rounded overflow-hidden shrink-0">${cover(t)}</div>
        <div class="min-w-0 flex-1"><h4 class="font-headline font-bold text-xl text-on-surface leading-tight line-clamp-3">${esc(t.title)}</h4>
          <p class="text-on-surface-v truncate">${link(t)}</p></div>
      </div>${body}`;
    el.innerHTML = html('');
    let e;
    try { e = await withNotes(t.id); } catch (err) { return; }  // somebody else's podcast: its name is enough
    if (playerState?.track?.id === t.id) el.innerHTML = html(`<div class="flex flex-wrap gap-1.5 pb-3">${[day(e.published), e.duration ? fmtHours(e.duration) : '', fmtSound(playerState.track)].filter(Boolean).map(_chip).join('')}</div>${notesHtml(e)}`);
  }

  // ── while it plays ───────────────────────────────────────

  /** At every state of the player: an episode's row moves on, and a while after a start, a pause or an end the server is asked again. */
  function onState(s) {
    const t = s.track, on = isEpisode(t);
    document.body.classList.toggle('plays-episode', on);
    Jumps.onState(s);
    if (on && mine === null && !asking) load();  // whether its name leads to a page
    const now = on ? `${t.id}:${!!s.playing}` : '';
    if (now !== was) {
      const both = was || now;
      was = now;
      begunAt = Date.now();
      _redraw();
      if (both) {
        clearTimeout(later);
        later = setTimeout(_readAgain, 1500);
      }
    }
    if (on && s.playing && s.by === s.profile && !s.incognito) _moveOn(t, s.position);  // somebody else's place is not this person's
  }

  /** The place on the page that shows it, without asking the server each second. */
  function _moveOn(t, position) {
    const e = currentView === 'playlist' ? Playlists.episodeHere(t.id) : currentView === 'podcast' ? page?.items.find(x => x.id === t.id) : _onTab() && likedOn ? liked?.items?.find(x => x.id === t.id) : _onTab() && mine?.go_on?.id === t.id ? mine.go_on : null;
    if (!e || !position) return;
    const since = Date.now() - begunAt;
    if (e.played) {  // heard once more, or said to be played: the server knows, half a minute after it began
      if (since > 35000 && Date.now() - replayAsked > 60000) {
        replayAsked = Date.now();
        _readAgain();
      }
      return;
    }
    if (position + 30 < e.position && since < 20000) return;  // it has not reached its place yet
    const before = leftText(e);
    drawn = '';
    e.duration ||= t.duration;
    e.position = position;
    e.new = false;
    if (leftText(e) !== before) _redraw();
  }

  function _redraw() {
    if (currentView === 'playlist') return Playlists.linesAgain();
    if (_onTab() && mine) return draw();
    if (currentView !== 'podcast' || !page) return;
    drawn = '';
    const list = $('podcast-lines');
    Keys.keep(list, () => { list.innerHTML = page.items.map(e => _lineHtml(e)).join('') || list.innerHTML; });
    _drawPlay();
  }

  /** Another person listens here now (profiles.js): their own ones. */
  function again() {
    person++;
    seq++;
    opened++;
    looks++;
    mine = liked = null;
    likedOn = likedBusy = false;
    likedAsked++;
    likedAt = 0;
    said.clear();
    finding = null;
    askedAt = checkedAt = asking = 0;
    notes.clear();
    clearTimeout(later);
    Bookmarks.again();
    YourBookmarks.again();
    Toasts.close('podcast');  // its Undo is about somebody else's
    for (const id of ['podcast-add', 'episode-about']) AppModal.hide(id);
    if (currentView === 'podcast') {
      page = null;
      fromApp = false;
      if (on || location.hash !== '#now') location.replace('#library/podcasts');
    } else page = null;
    if ($('podcast-body')) $('podcast-body').innerHTML = '';
    if (_onTab()) draw();
  }

  /** Whether podcasts are turned on here (GET /api/status): their tab, and what shows them. */
  function here(now, asked = changes) {
    if (!!now === on || asked !== changes) return;
    const before = on;
    on = !!now;
    document.querySelector('.browse-tab[data-mode="podcasts"]').classList.toggle('hidden', !on);
    const leave = !on && (currentView === 'podcast' || _onTab());
    if (!on && browseMode === 'podcasts') setBrowse('albums');
    if (before !== null) {
      again();  // before the address is set: it goes to the list from a podcast's page
      Playlists.placesChanged();
    }
    if (currentView === 'playlist') Playlists.linesAgain();  // why a line cannot be played: known only now
    if (leave && location.hash !== '#now') location.replace('#library');  // else the way back from that screen leads there (router.js)
  }

  /** The switch in Settings was used here. */
  function chosen(now) {
    changes++;
    here(now);
  }

  function _listen() {
    $('browse-body').addEventListener('click', e => { if (_onTab()) YourBookmarks.click(e); });
    for (const [box, items] of [['podcast-body', () => page?.items], ['browse-body', () => _onTab() && liked?.items]]) $(box).addEventListener('click', e => {
      const id = Number(e.target.closest('.pod-line')?.dataset.episode), one = id && (items() || []).find(x => x.id === id);
      if (!one || e.target.closest('.heart-btn')) return;
      const button = e.target.closest('.pod-more');
      if (button) _menu(button, one);
      else play(id);
    });
    document.addEventListener('keydown', e => {
      if (e.key === 'Escape' && !e.defaultPrevented && currentView === 'podcast' && !AppModal.top() && !queueIsOpen() && !NowPlaying.isOpen() && !e.target.closest?.('input')) close();
    });
  }

  if ($('podcast-body')) _listen();  // the lab has the rows, not the page
  return {
    here, chosen, changes: () => changes, off: () => on === false, draw, load, open, close, show, rest, filter, menu, leave, play, isOne, add, typed, look, yes, withNotes, notesHtml, inDrawer, link, follows, onState, again, day, showLiked, likesChanged, toggleLiked, loadLiked, marksChanged,
    post: _post, cover, onTab: _onTab,
    drawTab: () => { if (_onTab()) draw(); },
    showBookmarks: () => { likedOn = false; },
    begun, beside, leftText, bar, lineHtml: _lineHtml, goOnHtml: _goOnHtml,
    nameOf: id => shownTitle(_known(id)[0]),
  };
})();

Acts.of('Podcasts', Podcasts, 'add close filter load loadLiked menu open play rest toggleLiked typed yes');
