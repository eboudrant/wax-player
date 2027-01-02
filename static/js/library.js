// ─────────────────────────────────────────────────────────────────
//  LIBRARY: cover grid / cover wall (card markup follows More'Wax collection cards)
// ─────────────────────────────────────────────────────────────────

let albums = [];
let sortMode = localStorage.getItem('wp.sort') || 'added';  // nothing chosen yet: the newest albums first
let viewMode = localStorage.getItem('wp.view') || 'grid';
let likedOnly = false;
let tagFilter = '';
let allTags = [];
let likedTracks = [];
function playLikedTracks() { playerCommand('play', { track_ids: likedTracks.map(t => t.id) }); }
let _likedLost = false;  // they were asked for, and there was no answer

let _albumsJson = '';
let _albumsLoaded = false;  // the first list of the page: nothing to announce

let _albumsAsked = 0, _albumsShown = 0;  // the lists asked for, and the one shown

/** `regrouped`: the server says so. What the list does not show may be another then: a track's title (albumtitles.js). */
async function loadAlbums(regrouped = false) {
  const mine = ++_albumsAsked;
  const list = await apiGet('/api/albums', 60000);  // ms: a line that went away unseen must not end the asking (pollStatus waits for this)
  if (mine < _albumsShown) return;  // asked for before the one that is shown: it knows less
  _albumsShown = mine;
  const json = JSON.stringify(list);
  if (json !== _albumsJson) {  // the hourly rescan of an unchanged library does not redraw the wall
    const before = _albumsLoaded ? albums : null;
    if (typeof _playingAlbums !== 'undefined') _playingAlbums.clear();  // album ids may stand for other albums now
    _albumsLoaded = true;
    _albumsJson = json;
    albums = list;
    if (before) refreshTrackList();
    Labels.stale();
    renderLibrary();
    Selection.refresh();
    if (before) _announceNewAlbums(before, list);
  } else if (regrouped) {
    _playingAlbums.clear();
    refreshTrackList();
  }
  loadTags();
}

// ── new albums: a notice when music copied to the music folder shows up (server/scanner.py finds it) ──

/** Albums in a folder the library did not have before (not a regrouping: discs merged, a box set found). */
function _announceNewAlbums(before, after) {
  const sets = list => list.filter(a => a.set).map(a => `${a.id}:${a.discs}`).sort().join();
  if (sets(before) !== sets(after)) return;  // a set grouped, changed or taken apart (albumsets.js): no new music
  const ids = new Set(before.map(a => a.id));
  const folders = new Set(before.map(a => a.folder));
  const fresh = after.filter(a => !ids.has(a.id) && !folders.has(a.folder));
  if (!fresh.length) return;
  if (fresh.length > 1) {
    actionToast({ text: `${fresh.length} new albums`, sub: 'In the library, newest first', key: 'albums', action: ['Show', showRecentAlbums] });
    return;
  }
  const a = fresh[0];
  actionToast({
    cover: artUrl(a, 300), label: a.arriving ? 'New album, arriving' : 'New album', text: a.title, sub: a.artist, key: `album:${a.id}`,
    action: ['Show', () => showAlbum(a.id)],
  });
}

/** The library, newest first: where new albums are. */
function showRecentAlbums() {
  if (location.hash !== '#library') location.hash = '#library';
  const sel = document.getElementById('sort-select');
  if (sel) sel.value = 'added';
  setSort('added');
}

// ── filter chips: liked, tags ────────────────────────────

async function loadTags() {
  try {
    allTags = await apiGet('/api/tags');
  } catch (e) { /* those of before stay, and so does the filter */ }
  document.getElementById('tag-suggestions').innerHTML = allTags.map(t => `<option value="${esc(t.tag)}">`).join('');
  const gone = tagFilter && !allTags.some(t => t.tag === tagFilter);  // its last album lost it
  if (gone) tagFilter = '';
  renderChips();
  if (gone) renderLibrary();
}

let _chipsDrawn = '';
function renderChips() {
  const box = document.getElementById('library-chips');
  if (box.classList.contains('holding')) return;  // one is dragged: drawn when it is let go (order.js)
  const are = JSON.stringify([likedOnly, tagFilter, Order.may(), allTags]);
  if (are === _chipsDrawn && box.firstChild) return Order.place('tags');  // the same again: what has the focus or a menu stays
  _chipsDrawn = are;
  const chip = (label, active, onclick, icon = '') =>
    `<button class="filter-chip ${active ? 'active' : ''}" data-on-click="${onclick}">${icon}${label}</button>`;
  const html = [
    chip('Liked', likedOnly, 'toggleLikedOnly()', `<i class="bi ${likedOnly ? 'bi-heart-fill' : 'bi-heart'}"></i>`),
    ...Order.tags(allTags).map(t => chip(`${esc(t.tag)} <span class="opacity-60">${t.count}</span>`, tagFilter === t.tag, `setTagFilter(this.dataset.tag)`)
      .replace('<button ', () => `<button data-tag="${esc(t.tag)}" ${Order.may() ? 'aria-describedby="order-how"' : ''} `)),
  ];
  box.innerHTML = html.join('');
}

function setTagFilter(tag) {
  tagFilter = tagFilter === tag ? '' : tag;
  _chipsChanged();
}

async function toggleLikedOnly() {
  likedOnly = !likedOnly;
  renderChips();
  if (likedOnly) await loadLikedTracks();
  _chipsChanged();
}

async function loadLikedTracks() {
  try {
    likedTracks = await apiGet('/api/liked/tracks');
    _likedLost = false;
  } catch (e) {
    likedTracks = [];
    _likedLost = true;
  }
}

const likedAgain = () => loadLikedTracks().then(renderLibrary);

function onLikesChanged() {
  if (likedOnly) loadLikedTracks().then(renderLibrary);
  Podcasts.likesChanged();
}

/** Liked tracks above the wall, when the Liked chip is on and no search is typed. */
function _renderLikedTracks() {
  const box = document.getElementById('library-tracks');
  const q = (document.getElementById('filter-input')?.value || '').trim();
  if (!likedOnly || q.length >= 2 || browseMode !== 'albums') return;
  box.classList.remove('hidden');
  box.innerHTML = likedTracks.length
    ? `<div class="flex items-baseline gap-3 mb-3">
        <h3 class="font-headline font-bold text-2xl text-on-surface">Liked tracks</h3>
        <span class="font-label text-xs text-outline uppercase tracking-widest">${likedTracks.length}</span>
        <button class="ml-auto btn-ghost-new" data-on-click="playLikedTracks()"><i class="bi bi-play-fill"></i> Play all</button>
      </div>
      <div class="space-y-0.5" data-rows>${likedTracks.map(_trackResultHtml).join('')}</div>
      <h3 class="font-headline font-bold text-2xl text-on-surface mt-10">Liked albums</h3>`
    : `${_likedLost ? moreFailedHtml('likedAgain()', 'The liked tracks') : '<p class="text-sm text-outline mb-6">No liked track yet: use the heart on a track.</p>'}<h3 class="font-headline font-bold text-2xl text-on-surface">Liked albums</h3>`;
}

/** The order of the Random sort: a new one at each shuffle, kept between redraws (a rescan, a like) until the next. */
let _shuffleSeed = Math.floor(Math.random() * 2 ** 32);

/** A number from the seed and the album, the same for both until the next shuffle (a 32-bit integer hash). */
function _shuffleRank(a) {
  let h = (_shuffleSeed ^ Math.imul(a.id | 0, 0x9e3779b1)) >>> 0;
  h = Math.imul(h ^ (h >>> 16), 0x85ebca6b);
  h = Math.imul(h ^ (h >>> 13), 0xc2b2ae35);
  return (h ^ (h >>> 16)) >>> 0;
}

/** The shuffle button: the albums in a new random order. */
function shuffleAlbums() {
  _shuffleSeed = Math.floor(Math.random() * 2 ** 32);
  const sel = document.getElementById('sort-select');
  if (sel) sel.value = 'random';
  setSort('random');
}

function setSort(mode) {
  if (mode === 'random' && sortMode !== 'random') _shuffleSeed = Math.floor(Math.random() * 2 ** 32);
  sortMode = mode;
  localStorage.setItem('wp.sort', mode);
  renderLibrary();
}

function toggleViewMode() {
  viewMode = viewMode === 'wall' ? 'grid' : 'wall';
  localStorage.setItem('wp.view', viewMode);
  renderLibrary();
}

const _cmp = (a, b) => String(a || '').localeCompare(String(b || ''), undefined, { sensitivity: 'base', numeric: true });

/** Names with the same key are one artist, whatever their capital letters. */
const artistKey = name => String(name || '').trim().toLowerCase();

/** Text as it is typed in a search: no accents, no case ("beyonce" finds Beyoncé). */
const foldText = s => String(s || '').normalize('NFD').replace(/\p{M}/gu, '').replace(/\u2019/g, "'").toLowerCase();

/** The words of a search, as the track search reads them (server/database.py `_fts_query`): "mira," and "ac/dc" are words too. */
function searchWords(text) {
  const t = foldText(text).trim();
  return t.match(/[\p{L}\p{N}_]+/gu) || (t ? [t] : []);  // a name of signs only, like !!!, stays whole
}

const _spokenName = s => foldText(s).replace(/^[\s,.;:]+|[\s,.;:]+$/g, '').replace(/^the\s+/, '');

/** Whether the search text names this artist: 2 the whole name ("mira", also for "Mira feat. Someone"), 1 its beginning, 0 no. */
function namesArtist(text, artist) {
  const q = _spokenName(text);
  const name = _spokenName(artist);
  if (q.length < 2 || !name.startsWith(q)) return 0;
  return name === q || name.replace(/\s[([]?(feat\.?|ft\.?|featuring)\s.*$/, '') === q ? 2 : 1;
}

/** How near albums are to what was typed, asked for each: 3 its artist's or its own whole name, 2 the beginning of its artist's, 1 its title has each word,
 *  or a word of it begins so ("long way" for The Long Way Round), 0 it is found by something else: the folder, the genre, a tag. */
function albumNamed(text) {
  const q = _spokenName(text), words = searchWords(text);
  if (q.length < 2 || !words.length) return () => 0;
  return a => {
    const artist = namesArtist(text, a.artist);
    if (artist === 2 || q === _spokenName(a.title)) return 3;
    if (artist) return 2;
    const title = searchWords(a.title);
    return words.every(w => title.some(t => t.startsWith(w))) ? 1 : 0;
  };
}

/** Each of the words is somewhere in the album: its names, genre, year, format, folder or tags. */
function albumHas(a, words) {
  const hay = foldText(`${a.title} ${a.artist} ${a.genre} ${a.year || ''} ${a.format} ${a.folder} ${a.tags.join(' ')} ${(a.disc_names || []).map(d => d[1]).join(' ')}`);
  return words.every(w => hay.includes(w));
}

/** The albums of the page, sorted; `chips` false: without the Liked and tag buttons. */
function sortedFiltered(chips = true) {
  const q = (document.getElementById('filter-input')?.value || '').trim();
  let items = albums;
  const place = typeof browseAlbumFilter === 'function' ? browseAlbumFilter() : null;
  if (place) {
    items = items.filter(place);  // a genre, tag or folder: the Albums tab chips do not apply
  } else if (chips) {
    if (likedOnly) items = items.filter(a => a.liked);
    if (tagFilter) items = items.filter(a => a.tags.includes(tagFilter));
  }
  if (q && !browseIsList()) {
    const words = searchWords(q);
    items = items.filter(a => albumHas(a, words));
  }
  const sorters = {
    artist: (a, b) => _cmp(a.artist, b.artist) || (a.year - b.year) || _cmp(a.title, b.title),
    title: (a, b) => _cmp(a.title, b.title),
    year: (a, b) => (b.year - a.year) || _cmp(a.artist, b.artist),
    added: (a, b) => b.added_at - a.added_at,
    random: (a, b) => _shuffleRank(a) - _shuffleRank(b) || a.id - b.id,
  };
  items = [...items].sort(sorters[sortMode] || sorters.artist);
  if (q && !place && !browseIsList()) {  // the artist or the album named, then those that only mention the name
    const near = albumNamed(q), rank = new Map(items.map(a => [a, near(a)]));
    items.sort((a, b) => rank.get(b) - rank.get(a));
  }
  return items;
}

function _coverHtml(a, cls) {
  const src = artUrl(a, 300);
  return src
    ? `<img alt="" src="${esc(src)}" loading="lazy" class="${cls}" data-broken="record">`
    : `<i class="bi bi-vinyl text-3xl text-outline-v"></i>`;
}

/** An album still being copied to the music folder (server/scanner.py): its tracks so far, more on the way. */
function arrivingBadge(a) {
  return a.arriving
    ? `<span class="arriving-badge" title="Still being copied: ${a.track_count} track${a.track_count === 1 ? '' : 's'} so far"><i class="bi bi-arrow-down-circle"></i> Arriving</span>`
    : '';
}

/** "Disc 2: Low Tide": the disc the search found in a set or a box set, when its title does not say it. */
function _foundDisc(a) {
  const words = searchWords(document.getElementById('filter-input')?.value);
  if (!a.disc_names || !words.length || browseIsList()) return '';
  const own = foldText(`${a.title} ${a.artist}`);
  const missing = words.filter(w => !own.includes(w));
  const d = missing.length && a.disc_names.find(([, name]) => missing.every(w => foldText(name).includes(w)));
  return d ? `Disc ${d[0]}: ${d[1]}` : '';
}

/** The play button on a cover: it opens AlbumMenu. On the small covers it is beside the part that turns over. */
function albumPlayButton(a) {
  const label = esc(`Play or queue ${a.title}`);
  return `<button type="button" class="album-play" aria-haspopup="menu" aria-expanded="false" aria-label="${label}" title="Play or queue"
          data-on-click="event.stopPropagation();AlbumMenu.toggle(this, ${a.id})"><i class="bi bi-play-fill"></i></button>`;
}

/** Play now, Play next, Add to queue: the menu of the play button on a cover. */
const AlbumMenu = {
  toggle: (el, id) => PopMenu.toggle(el, `album:${id}`, () => [  // by album: the covers may have been drawn again since
    { name: 'Play now', icon: 'bi-play-fill', run: () => playAlbum(id, 0) },
    { name: 'Play next', icon: 'bi-arrow-return-right', run: () => queueAlbum(id, 'next') },
    { name: 'Add to queue', icon: 'bi-plus-lg', run: () => queueAlbum(id, 'end') },
    ...Playlists.forAdding(() => Playlists.addAlbum(id)),
  ]),
};

/** An album as it is said: its title and its artist. */
const _said = a => [a.title, a.artist].filter(Boolean).join(', ');

function albumCardHtml(a) {
  const disc = _foundDisc(a);
  return `
    <div class="flex flex-col gap-3 group cursor-pointer" data-album-id="${a.id}" data-on-click="Selection.tap(${a.id})" title="${esc(a.folder)}">
      <div class="select-on aspect-square bg-surface-low rounded-lg overflow-hidden relative shadow-2xl cover-grows flex items-center justify-center">
        ${_coverHtml(a, 'w-full h-full object-cover')}
        ${arrivingBadge(a)}
        ${albumPlayButton(a)}
      </div>
      <div class="flex flex-col gap-1">
        <h3 ${rowKey(_said(a))} data-slide class="font-headline font-bold text-sm leading-tight text-on-surface truncate">${esc(a.title)}</h3>
        <p class="font-body text-xs text-on-surface-v truncate">${esc(a.artist)}</p>
        ${disc ? `<p class="text-xs text-primary truncate">${esc(disc)}</p>` : ''}
        <div class="flex items-center gap-2 mt-1 min-w-0">
          ${a.year ? `<span class="font-label text-3xs text-outline uppercase tracking-widest">${a.year}</span><span class="w-1 h-1 bg-outline-v rounded-full shrink-0"></span>` : ''}
          ${a.discs > 1 ? `<span class="font-label text-3xs text-outline uppercase tracking-widest shrink-0">${a.discs} discs</span><span class="w-1 h-1 bg-outline-v rounded-full shrink-0"></span>` : ''}
          <span class="font-label text-3xs text-outline uppercase tracking-widest truncate">${esc(a.format)}</span>
        </div>
      </div>
    </div>`;
}

function wallCardHtml(a) {
  return `
    <div class="wall-card aspect-square" data-album-id="${a.id}" data-on-click="Selection.tap(${a.id})" title="${esc(a.folder)}">
      <div class="wall-card-inner">
        <div class="wall-card-front select-on flex items-center justify-center bg-surface-low relative">
          ${_coverHtml(a, 'w-full h-full object-cover')}
          ${arrivingBadge(a)}
        </div>
        <div class="wall-card-back">
          <p ${rowKey(_said(a))} class="font-headline font-bold text-xs text-on-surface leading-tight text-center px-2 line-clamp-2">${esc(a.title)}</p>
          <p class="font-body text-3xs text-on-surface-v text-center px-2 truncate w-full mt-1">${esc(a.artist)}</p>
          ${a.year || a.discs > 1 ? `<span class="mt-2 text-4xs font-label uppercase tracking-widest text-outline">${[a.year || '', a.discs > 1 ? `${a.discs} discs` : ''].filter(Boolean).join(' · ')}</span>` : ''}
        </div>
      </div>
      ${albumPlayButton(a)}
    </div>`;
}

let _albumsShowAll = false;  // of a search that names an artist or an album; back to one or two rows when the text changes

/** A search that names an artist or an album: the albums come above the tracks found, the first rows of them. Otherwise the tracks are above. */
function _albumsFirst(items) {
  const q = document.getElementById('filter-input')?.value || '';
  return browseMode === 'albums' && !!items.length && albumNamed(q)(items[0]) > 0;
}

function _placeAlbums(first, total = 0, shown = 0) {
  const grid = document.getElementById('library-grid');
  const more = document.getElementById('library-albums-more');
  const tracks = document.getElementById('library-tracks');
  const head = document.getElementById('library-albums-head');
  if (first !== (more.nextElementSibling === tracks)) (first ? more.after(tracks) : head.before(tracks));
  tracks.classList.toggle('albums-above', first);  // its own "Albums" heading is for the albums below it
  grid.classList.toggle('mb-12', first && shown >= total);
  head.classList.toggle('hidden', !first);
  head.querySelector('span').textContent = total;
  more.classList.toggle('hidden', !first || shown >= total);
  more.querySelector('button').textContent = `Show all ${total} albums`;
}

function showAllAlbumsFound() {
  const grid = document.getElementById('library-grid'), had = grid.children.length;
  _albumsShowAll = true;
  renderLibrary();
  grid.children[had]?.querySelector('[data-act]')?.focus({ preventScroll: true });  // the button is gone: on with the first that is new
}

/** The Liked and tag buttons that are on, as HTML: “Liked” and “late night”; '' without any. */
function chipsOn() {
  return [likedOnly ? 'Liked' : '', tagFilter].filter(Boolean).map(n => `“${esc(n)}”`).join(' and ');
}

/** No album found: says so. With a Liked or tag button on it also says where it looked, what there is elsewhere, and offers that. */
function _noAlbumHtml() {
  const on = browseMode === 'albums' && _filterText() ? chipsOn() : '';
  if (!on) return '<p class="text-sm text-outline">No album matches.</p>';
  const elsewhere = sortedFiltered(false).length;
  return `<p id="library-narrowed" class="text-sm text-on-surface-v">No album matches in ${on}${elsewhere ? `, ${elsewhere} in the whole library` : ''}.
    <button class="ml-2 text-primary hover:text-primary-dim" data-on-click="clearChips()">Search the whole library</button></p>`;
}

/** The text is searched within the Liked and tag buttons: the tracks too. */
function _chipsChanged() {
  renderChips();
  renderLibrary();
  if (_filterText()) searchTracks(document.getElementById('filter-input').value);
}

function clearChips() {
  likedOnly = false;
  tagFilter = '';
  _chipsChanged();
}

function renderLibrary() {
  document.getElementById('loading').classList.add('hidden');
  const grid = document.getElementById('library-grid');
  if (!renderBrowseBody()) {  // a list of genres, tags or tracks, or a folder holding only folders
    grid.innerHTML = '';
    _placeAlbums(false);
    document.getElementById('library-tracks').classList.add('hidden');
    document.getElementById('library-empty').classList.toggle('hidden', !!albums.length || ['tracks', 'playlists', 'podcasts', 'radio'].includes(browseMode));
    return;
  }
  if (browseMode !== 'albums') {
    document.getElementById('library-tracks').classList.add('hidden');
  } else {
    _renderLikedTracks();
  }
  if (!likedOnly && (document.getElementById('filter-input')?.value || '').trim().length < 2) {
    document.getElementById('library-tracks').classList.add('hidden');
  }
  const empty = document.getElementById('library-empty');
  const toggle = document.getElementById('view-toggle');
  if (toggle) toggle.innerHTML = `<i class="bi ${viewMode === 'wall' ? 'bi-grid' : 'bi-grid-3x3'}"></i>`;

  let items = sortedFiltered();
  const first = _albumsFirst(items);
  if (!first) _placeAlbums(false);
  if (!albums.length) {
    grid.innerHTML = '';
    empty.classList.remove('hidden');
    return;
  }
  empty.classList.add('hidden');

  if (!items.length) {
    grid.className = '';
    grid.innerHTML = _noAlbumHtml();
    if (document.getElementById('library-narrowed')) {  // seen at once, not under the tracks
      _placeAlbums(true);
      document.getElementById('library-albums-head').querySelector('span').textContent = '';
    }
    return;
  }
  if (viewMode === 'wall') {
    grid.className = 'grid grid-cols-4 md:grid-cols-6 lg:grid-cols-[repeat(auto-fill,minmax(110px,1fr))] gap-1';
  } else {
    grid.className = 'grid grid-cols-2 md:grid-cols-3 lg:grid-cols-[repeat(auto-fill,minmax(190px,1fr))] gap-x-6 gap-y-12';
  }
  if (first) {
    const total = items.length;
    const columns = getComputedStyle(grid).gridTemplateColumns.split(' ').length;
    if (!_albumsShowAll) items = items.slice(0, columns * (viewMode === 'wall' || columns < 4 ? 2 : 1));  // the tracks stay in reach
    _placeAlbums(true, total, items.length);
  }
  Keys.keep(grid, () => { grid.innerHTML = items.map(viewMode === 'wall' ? wallCardHtml : albumCardHtml).join(''); });
  _watchWall(grid);
  Selection.mark();
}

let _wallWatch = null;

/** Marks the albums on the screen, or less than a screen away; the browser skips the others until they come near (styles.css). */
function _watchWall(grid) {
  _wallWatch?.disconnect();
  const first = grid.firstElementChild;
  if (!first || !window.IntersectionObserver) return;
  first.dataset.near = '';
  const h = first.offsetHeight;
  if (h) grid.style.setProperty('--card-h', `${h}px`);  // the room kept for one that is skipped
  _wallWatch = new IntersectionObserver(seen => {
    if (!grid.offsetWidth) return;  // another page is open: the wall comes back as it was
    for (const e of seen) e.target.toggleAttribute('data-near', e.isIntersecting);
  }, { rootMargin: '100% 0px' });
  for (const card of grid.children) _wallWatch.observe(card);
}

Acts.add({ clearChips, likedAgain, playLikedTracks, setTagFilter, showAllAlbumsFound, shuffleAlbums, toggleLikedOnly, toggleViewMode });
Acts.of('AlbumMenu', AlbumMenu, 'toggle');
