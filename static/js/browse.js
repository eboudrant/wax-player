// ─────────────────────────────────────────────────────────────────
//  BROWSE: the library by albums, artists, genres, tags, folders, or as one long track list
//  Routes: #library, #library/playlists[/deleted] (playlists.js), #library/podcasts (podcasts.js), #library/radio (radio.js), #library/artists[/<artist>], #library/genres[/<genre>], #library/labels[/<id>] (labels.js), #library/tags[/<tag>],
//          #library/folders[/<path>], #library/tracks
// ─────────────────────────────────────────────────────────────────

const BROWSE_MODES = ['albums', 'playlists', 'podcasts', 'radio', 'artists', 'genres', 'labels', 'tags', 'folders', 'tracks'];
let browseMode = 'albums';
let browseValue = '';  // the genre (its key), label (its id), tag or folder being looked at; '' for the list of them
const NO_GENRE = '~none';  // the place for albums without a genre tag, or without a label

function browseHash(mode = browseMode, value = browseValue) {
  if (mode === 'albums') return '#library';
  return `#library/${mode}${value ? `/${encodeURIComponent(value)}` : ''}`;
}

/** Hash -> browse state, from the router. Keeps each place's scroll position, like the views do. */
function setBrowse(mode, value = '') {
  if (!BROWSE_MODES.includes(mode) || (mode === 'podcasts' && Podcasts.off()) || (mode === 'radio' && Radio.off())) mode = 'albums';
  if (mode === browseMode && value === browseValue) return;
  const onScreen = currentView === 'library';
  if (onScreen) _viewScroll[browseHash()] = window.scrollY;
  browseMode = mode;
  browseValue = value;
  PageTitle.look();
  if (!_albumsLoaded && !['tracks', 'playlists', 'podcasts', 'radio'].includes(mode)) return;  // not loaded yet: loadAlbums() renders
  renderLibrary();
  if (mode === 'albums') searchTracks(document.getElementById('filter-input').value);
  if (onScreen) window.scrollTo(0, _viewScroll[browseHash()] || 0);
}

function goBrowse(mode, value = '') {
  location.hash = browseHash(mode, value);  // routeFromHash -> setBrowse; Back returns here
}

// ── genres: "Pop, Rock" counts for both, "electronic" and "Electronic" are one (as in the library statistics) ──

function albumGenres(a) {
  const out = new Map();
  for (const g of String(a.genre || '').split(/[,;/]/)) {
    const name = g.trim();
    if (name && !out.has(name.toLowerCase())) out.set(name.toLowerCase(), name[0].toUpperCase() + name.slice(1));
  }
  return out;  // key -> display name
}

// ── artists: the album artist; "The Beatles" sorts under B ──

const _sortName = name => String(name || '').replace(/^(the|a|an|les|la|le|los|las|die)\s+/i, '');

function artistHash(name) {
  return browseHash('artists', artistKey(name));
}

function _groups(kind) {
  const groups = new Map();
  const add = (key, name, a) => {
    if (!groups.has(key)) groups.set(key, { key, name, albums: [] });
    groups.get(key).albums.push(a);
  };
  for (const a of albums) {
    if (kind === 'genres') {
      const gs = albumGenres(a);
      if (!gs.size) add('', 'No genre', a);
      gs.forEach((name, key) => add(key, name, a));
    } else if (kind === 'artists') {
      add(artistKey(a.artist), a.artist || 'Unknown artist', a);
    } else {
      a.tags.forEach(t => add(t, t, a));
    }
  }
  return [...groups.values()];
}

/** The groups of a place, searched and in the order chosen; the albums without a genre at the end. */
function _groupList(kind, q, sort) {
  const wanted = foldText(q);
  const byName = kind === 'artists' ? (x, y) => _cmp(_sortName(x.name), _sortName(y.name)) : (x, y) => _cmp(x.name, y.name);
  return _groups(kind).filter(g => !wanted || foldText(g.name).includes(wanted))
    .sort((x, y) => (kind === 'genres' && (x.key === '') - (y.key === '')) || (sort === 'count' && y.albums.length - x.albums.length) || byName(x, y));
}

// ── folders ──────────────────────────────────────────────

/** Sub-folders and albums right in `path` ('' for the top). A sub-folder holding just one album shows as that album. */
function _folderLevel(path) {
  const prefix = path ? `${path}/` : '';
  const here = [];
  const kids = new Map();
  for (const a of albums) {
    if (a.folder === path) { here.push(a); continue; }
    if (!a.folder.startsWith(prefix)) continue;
    const name = a.folder.slice(prefix.length).split('/')[0];
    if (!kids.has(name)) kids.set(name, []);
    kids.get(name).push(a);
  }
  const folders = [];
  for (const [name, list] of kids) {
    const full = prefix + name;
    if (list.length === 1 && list[0].folder === full) here.push(list[0]);
    else folders.push({ name, path: full, albums: list });
  }
  folders.sort((x, y) => _cmp(x.name, y.name));
  return { folders, here };
}

/** Albums shown in the grid of the current place, or null when the whole library is (Albums tab). */
function browseAlbumFilter() {
  if (browseMode === 'genres' && browseValue !== '') {
    return a => browseValue === NO_GENRE ? !albumGenres(a).size : albumGenres(a).has(browseValue);
  }
  if (browseMode === 'labels' && browseValue) return Labels.filter(browseValue);
  if (browseMode === 'tags' && browseValue) return a => a.tags.includes(browseValue);
  if (browseMode === 'artists' && browseValue) return a => artistKey(a.artist) === browseValue;
  if (browseMode === 'folders') {
    const ids = new Set(_folderLevel(browseValue).here.map(a => a.id));
    return a => ids.has(a.id);
  }
  return null;
}

/** True when the page shows a list of genres, labels, tags or tracks rather than an album grid. */
function browseIsList() {
  return ['tracks', 'playlists', 'podcasts', 'radio'].includes(browseMode) || (['artists', 'genres', 'labels', 'tags'].includes(browseMode) && browseValue === '');
}

// ── the header: tabs, sort options per place ─────────────

const ALBUM_SORTS = [['artist', 'Artist'], ['added', 'Recent'], ['title', 'Title'], ['year', 'Year'], ['random', 'Random']];
const GROUP_SORTS = [['count', 'Most albums'], ['name', 'Name']];
const TRACK_SORTS = [
  ['artist', 'Artist', false], ['title', 'Title', false], ['album', 'Album', false], ['year', 'Year', true],
  ['duration', 'Length', true], ['added', 'Date added', true], ['plays', 'Most played', true],
  ['played', 'Last played', true], ['quality', 'Quality', true],
];
let groupSort = localStorage.getItem('wp.groupSort') || 'count';
let artistSort = localStorage.getItem('wp.artistSort') || 'name';  // artists read best A to Z
// nothing chosen yet: the newest tracks first (a choice is saved with its direction, setTrackSort)
let trackSort = localStorage.getItem('wp.trackSort') || 'added';
let trackDesc = localStorage.getItem('wp.trackSort') ? localStorage.getItem('wp.trackDesc') === '1' : true;

function _renderBrowseChrome() {
  document.querySelectorAll('#browse-tabs [data-mode]').forEach(b => {
    const on = b.dataset.mode === browseMode;
    b.classList.toggle('active', on);
    b.setAttribute('aria-current', on ? 'page' : 'false');
  });
  _showTab();
  const select = document.getElementById('sort-select');
  const sorts = browseMode === 'tracks' ? TRACK_SORTS : browseMode === 'playlists' ? Playlists.SORTS : browseIsList() ? GROUP_SORTS : ALBUM_SORTS;
  const value = browseMode === 'tracks' ? trackSort : browseMode === 'playlists' ? Playlists.sort() : browseIsList() ? (browseMode === 'artists' ? artistSort : groupSort) : sortMode;
  const html = sorts.map(([v, label]) => `<option value="${v}">${label}</option>`).join('');
  if (select.innerHTML !== html) select.innerHTML = html;
  select.value = value;
  if (browseMode !== 'podcasts') document.getElementById('podcast-add-wide').classList.remove('md:inline-flex');
  if (browseMode !== 'radio') document.getElementById('radio-add-wide').classList.remove('md:inline-flex');
  document.getElementById('sort-box').classList.toggle('hidden', ['podcasts', 'radio'].includes(browseMode));  // they are in the order of their names
  const dir = document.getElementById('sort-dir');
  dir.classList.toggle('hidden', browseMode !== 'tracks');
  dir.innerHTML = `<i class="bi ${trackDesc ? 'bi-sort-down-alt' : 'bi-sort-up-alt'}"></i>`;
  dir.title = trackDesc ? 'Descending' : 'Ascending';
  const shuffle = document.getElementById('shuffle-albums');  // albums only: a list or the tracks have no random order
  shuffle.classList.toggle('hidden', browseIsList());
  shuffle.classList.toggle('text-primary', !browseIsList() && sortMode === 'random');
  shuffle.setAttribute('aria-pressed', String(!browseIsList() && sortMode === 'random'));
  Object.assign(document.getElementById('view-toggle').style, { visibility: browseIsList() ? 'hidden' : '', display: ['podcasts', 'radio'].includes(browseMode) ? 'none' : '' });
  document.getElementById('library-chips').classList.toggle('hidden', browseMode !== 'albums');
  document.getElementById('filter-input').placeholder = {
    tracks: 'Search tracks…', playlists: 'Search playlists…', podcasts: 'Search podcasts…', radio: say('radio.search'), genres: browseValue === '' ? 'Find a genre…' : undefined, tags: browseValue ? undefined : 'Find a tag…',
    labels: browseValue ? undefined : 'Find a label…', artists: browseValue ? undefined : 'Find an artist…',
  }[browseMode] || 'Search tracks, albums, artists, folders…';
}

/** The tabs are wider than a phone: the chosen one comes into view, and the names fade at an edge with more behind it (styles.css). */
let _tabShown = '';
function _showTab() {
  const box = document.getElementById('browse-tabs'), on = box.querySelector('.active');
  if (on && _tabShown !== browseMode && box.offsetWidth) {
    _tabShown = browseMode;
    box.scrollLeft = on.offsetLeft - box.offsetLeft - (box.offsetWidth - on.offsetWidth) / 2;
  }
  _fadeTabs();
}
function _fadeTabs() {
  const box = document.getElementById('browse-tabs');
  box.toggleAttribute('data-before', box.scrollLeft > 4);
  box.toggleAttribute('data-after', box.scrollLeft + box.offsetWidth < box.scrollWidth - 4);
}
if (document.getElementById('browse-tabs')) {  // the lab has the lists without the bar
  document.getElementById('browse-tabs').addEventListener('scroll', _fadeTabs, { passive: true });
  window.addEventListener('resize', _fadeTabs);
}

function onSortChange(value) {
  if (browseMode === 'tracks') {
    const def = TRACK_SORTS.find(s => s[0] === value);
    setTrackSort(value, def ? def[2] : false);
  } else if (browseMode === 'playlists') {
    Playlists.setSort(value);
    renderLibrary();
  } else if (browseIsList()) {
    if (browseMode === 'artists') {
      artistSort = value;
      localStorage.setItem('wp.artistSort', value);
    } else {
      groupSort = value;
      localStorage.setItem('wp.groupSort', value);
    }
    renderLibrary();
  } else {
    setSort(value);
  }
}

function toggleTrackDir() {
  setTrackSort(trackSort, !trackDesc);
}

function setTrackSort(sort, desc) {
  trackSort = sort;
  trackDesc = desc;
  localStorage.setItem('wp.trackSort', sort);
  localStorage.setItem('wp.trackDesc', desc ? '1' : '0');
  renderLibrary();
}

/** The search box: albums filter at once, the track list asks the server. */
let _filterTimer = null;
function onFilterInput() {
  const value = document.getElementById('filter-input').value;
  document.getElementById('filter-clear').style.display = value ? 'block' : 'none';
  if (browseMode === 'tracks') {
    clearTimeout(_filterTimer);
    _filterTimer = setTimeout(renderLibrary, 250);
    return;
  }
  _albumsShowAll = false;
  renderLibrary();
  if (browseMode === 'albums') searchTracks(value);  // the matching tracks above the wall: on the Albums tab only
}

function clearFilter() {
  document.getElementById('filter-input').value = '';
  onFilterInput();
  searchTracks('');
}

// ── the page body above (or instead of) the album grid ───

function _filterText() {
  return (document.getElementById('filter-input')?.value || '').trim().toLowerCase();
}

function _mosaicHtml(list, icon) {
  const seen = new Set();  // the discs of one release often share a cover
  const covers = list.filter(a => a.art_hash && !seen.has(a.art_hash) && seen.add(a.art_hash)).slice(0, 4);
  if (!covers.length) return `<div class="browse-mosaic flex items-center justify-center"><i class="bi ${icon} text-4xl text-outline-v"></i></div>`;
  if (covers.length < 4) return `<div class="browse-mosaic"><img alt="" src="${esc(artUrl(covers[0]))}" loading="lazy" class="w-full h-full object-cover"></div>`;
  return `<div class="browse-mosaic grid grid-cols-2">${covers.map(a => `<img alt="" src="${esc(artUrl(a))}" loading="lazy" class="w-full h-full object-cover">`).join('')}</div>`;
}

function _groupCardHtml(g, icon, onclick, round = false) {
  return `
    <button class="browse-card group${round ? ' browse-card-round' : ''}" data-on-click="${onclick}">
      ${_mosaicHtml(g.albums, icon)}
      <h3 class="font-headline font-bold text-sm leading-tight text-on-surface truncate mt-3">${esc(g.name)}</h3>
      <p class="font-label text-3xs text-outline uppercase tracking-widest mt-1">${g.albums.length} album${g.albums.length === 1 ? '' : 's'}</p>
    </button>`;
}

const _CARD_GRID = 'grid grid-cols-2 md:grid-cols-3 lg:grid-cols-[repeat(auto-fill,minmax(190px,1fr))] gap-x-6 gap-y-10';
const _ARTIST_GRID = 'grid grid-cols-3 md:grid-cols-4 lg:grid-cols-[repeat(auto-fill,minmax(150px,1fr))] gap-x-5 gap-y-8';  // many more artists than genres

/** `more`: a button behind them, as HTML. */
function _browseHeaderHtml(crumbs, title, count, whole = false, more = '') {
  const path = crumbs.map(([label, hash]) => `<a class="album-back" href="${esc(hash)}">${esc(label)}</a>`).join('<i class="bi bi-chevron-right text-3xs text-outline-v"></i>');
  return `
    <div class="mb-8">
      <div class="flex flex-wrap items-center gap-2 mb-2">${path}</div>
      <div class="flex flex-wrap items-baseline gap-x-3 min-w-0">
        <h2 class="font-headline font-bold text-3xl text-on-surface ${whole ? 'line-clamp-2 break-words' : 'truncate'} max-w-full" data-page-name>${esc(title)}</h2>
        <span class="font-label text-xs text-outline uppercase tracking-widest shrink-0">${esc(count)}</span>${more}
      </div>
    </div>`;
}

/** Fills #browse-body; returns false when nothing else (album grid) is to be shown. */
function renderBrowseBody() {
  _renderBrowseChrome();
  const box = document.getElementById('browse-body');
  const q = _filterText();
  if (browseMode === 'albums') {
    box.innerHTML = '';
    return true;
  }
  if (browseMode === 'tracks') {
    renderTrackList();
    return false;
  }
  if (browseMode === 'playlists') {
    Playlists.draw();
    return false;
  }
  if (browseMode === 'podcasts') {
    Podcasts.draw();
    return false;
  }
  if (browseMode === 'radio') {
    Radio.draw();
    return false;
  }
  if (browseMode === 'artists') {
    const groups = _groups('artists');
    if (browseValue === '') {
      const list = _groupList('artists', q, artistSort);
      box.innerHTML = list.length
        ? `<div class="${_ARTIST_GRID}">${list.map(g => _groupCardHtml(g, 'bi-person', 'goBrowse(\'artists\', this.dataset.key)', true)
          .replace('<button ', () => `<button data-key="${esc(g.key)}" `)).join('')}</div>`
        : '<p class="text-sm text-outline">Nothing matches.</p>';
      return false;
    }
    const g = groups.find(x => x.key === browseValue);
    const tracks = g ? g.albums.reduce((n, a) => n + (a.track_count || 0), 0) : 0;
    box.innerHTML = _browseHeaderHtml([['Artists', browseHash('artists', '')]], g ? g.name : browseValue,
      g ? `${g.albums.length} album${g.albums.length === 1 ? '' : 's'} · ${tracks} tracks` : 'no album');
    return true;
  }
  if (browseMode === 'labels') {
    if (browseValue) return Labels.drawOne(box, browseValue);
    Labels.draw(box, q, groupSort);
    return false;
  }
  if (browseMode === 'genres' || browseMode === 'tags') {
    const groups = _groups(browseMode);
    if (browseValue === '') {
      const list = _groupList(browseMode, q, groupSort);
      const enc = g => browseMode === 'genres' && g.key === '' ? NO_GENRE : g.key;
      box.innerHTML = list.length
        ? `<div class="${_CARD_GRID}">${list.map(g => _groupCardHtml(g, browseMode === 'genres' ? 'bi-music-note-beamed' : 'bi-tag',
          `goBrowse('${browseMode}', this.dataset.key)`).replace('<button ', () => `<button data-key="${esc(enc(g))}" `)).join('')}</div>`
        : `<p class="text-sm text-outline">${browseMode === 'tags' && !groups.length ? 'No tag yet: add tags on an album page.' : 'Nothing matches.'}</p>`;
      return false;
    }
    const key = browseValue === NO_GENRE ? '' : browseValue;
    const g = groups.find(x => x.key === key);
    const label = browseMode === 'genres' ? 'Genres' : 'Tags';
    box.innerHTML = _browseHeaderHtml([[label, browseHash(browseMode, '')]], g ? g.name : browseValue, g ? `${g.albums.length} albums` : 'no album');
    return true;
  }
  // folders
  const { folders, here } = _folderLevel(browseValue);
  const parts = browseValue ? browseValue.split('/') : [];
  const crumbs = [['Folders', browseHash('folders', '')]];
  parts.slice(0, -1).forEach((p, i) => crumbs.push([p, browseHash('folders', parts.slice(0, i + 1).join('/'))]));
  // by its name, or by an album in it: what found this folder still finds the folders inside
  const name = foldText(q), words = searchWords(q);
  const shown = folders.filter(f => !q || foldText(f.name).includes(name) || f.albums.some(a => albumHas(a, words)));
  const total = here.length + folders.reduce((n, f) => n + f.albums.length, 0);
  box.innerHTML = (browseValue ? _browseHeaderHtml(crumbs.length > 1 ? crumbs : [crumbs[0]], parts[parts.length - 1], `${total} albums`) : '') +
    (shown.length ? `<div class="${_CARD_GRID} ${here.length ? 'mb-12' : ''}">${shown.map(f =>
      _groupCardHtml(f, 'bi-folder2', 'goBrowse(\'folders\', this.dataset.path)').replace('<button ', () => `<button data-path="${esc(f.path)}" title="${esc(f.path)}" `)).join('')}</div>` : '');
  return !shown.length || (q ? here.some(a => albumHas(a, words)) : here.length > 0);  // false: no album here, and that needs no words under the folders
}

// ── tracks: the whole library, sorted on the server, loaded a page at a time while scrolling ──

const TRACK_PAGE = 200;
const _tl = { key: '', tracks: [], total: 0, loading: false, failed: false, seq: 0 };
let _tlObserver = null;

function _tlKey() {
  return JSON.stringify([trackSort, trackDesc, _filterText()]);
}

async function _loadTrackPage() {
  if (_tl.loading || (_tl.key && _tl.tracks.length >= _tl.total && _tl.total)) return;
  const key = _tlKey();
  if (key !== _tl.key) Object.assign(_tl, { key, tracks: [], total: 0 });
  _tl.loading = true;
  _tl.failed = false;
  const seq = ++_tl.seq;
  let had = 0;
  try {
    const params = new URLSearchParams({ sort: trackSort, offset: _tl.tracks.length, limit: TRACK_PAGE, q: _filterText() });
    if (trackDesc) params.set('desc', '1');
    const r = await apiGet(`/api/tracks?${params}`);
    if (seq !== _tl.seq || key !== _tlKey()) return;
    had = r.total === _tl.total ? _tl.tracks.length : 0;  // another count: its line above the list too
    _tl.tracks.push(...r.tracks);
    _tl.total = r.total;
    _tl.loaded = true;
  } catch (e) {
    if (seq === _tl.seq) _tl.failed = true;  // its button asks again, never the list by itself
  } finally {
    if (seq === _tl.seq) _tl.loading = false;
  }
  if (browseMode === 'tracks' && !(had && _addTrackRows(had))) _drawTrackList();
}

/** The library changed: as many tracks as there were are asked for again, and the list stays as it is until they are here. */
async function refreshTrackList() {
  if (browseMode !== 'tracks' || !_tl.loaded || _tl.key !== _tlKey()) {
    _tl.key = '';  // read anew when it is looked at
    return;
  }
  const key = _tl.key, had = _tl.tracks.length;
  const seq = ++_tl.seq;
  _tl.loading = true;
  const tracks = [];
  let total;
  try {
    do {
      const params = new URLSearchParams({ sort: trackSort, offset: tracks.length, limit: Math.max(TRACK_PAGE, Math.min(500, had - tracks.length)), q: _filterText() });
      if (trackDesc) params.set('desc', '1');
      const r = await apiGet(`/api/tracks?${params}`);
      if (seq !== _tl.seq) return;
      if (key !== _tlKey()) {
        _tl.key = '';  // read anew when it is looked at
        return;
      }
      tracks.push(...r.tracks);
      total = r.total;
      if (!r.tracks.length) break;
    } while (tracks.length < Math.min(had, total));
    Object.assign(_tl, { tracks, total, failed: false });
  } catch (e) {
    if (seq === _tl.seq) _tl.key = '';  // the next look reads it anew
    return;
  } finally {
    if (seq === _tl.seq) _tl.loading = false;
  }
  if (browseMode === 'tracks') _drawTrackList();
}

function renderTrackList() {
  if (_tl.key !== _tlKey()) {
    _tl.seq++;  // a page still loading for the old order is dropped
    Object.assign(_tl, { key: _tlKey(), tracks: [], total: 0, loading: false, loaded: false, failed: false });
    _drawTrackList();
    _loadTrackPage();
  } else {
    _drawTrackList();
    if (!_tl.loaded && !_tl.loading && !_tl.failed) _loadTrackPage();  // its answer came while something else was typed
  }
}

function _quality(t) {
  const codec = (t.codec || '').toUpperCase().replace('PCM_S16LE', 'WAV').replace(/^PCM.*/, 'PCM');
  const rate = t.sample_rate ? `${+(t.sample_rate / 1000).toFixed(1)}` : '';
  return [codec, t.bits && rate ? `${t.bits}/${rate}` : rate].filter(Boolean).join(' ');
}

function _shortDate(sec) {
  return sec ? new Date(sec * 1000).toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' }) : '';
}

function _tlHeaderHtml() {
  const dateCol = trackSort === 'played' ? ['played', 'Last played'] : ['added', 'Added'];
  const col = (sort, label, cls = '') => {
    const on = trackSort === sort;
    const def = TRACK_SORTS.find(s => s[0] === sort);
    return `<button class="tl-sort ${cls} ${on ? 'active' : ''}" aria-sort="${on ? (trackDesc ? 'descending' : 'ascending') : 'none'}"
      data-on-click="setTrackSort('${sort}', ${on ? !trackDesc : def[2]})">${label}${on ? ` <i class="bi ${trackDesc ? 'bi-arrow-down' : 'bi-arrow-up'}"></i>` : ''}</button>`;
  };
  return `
    <div class="tl-row tl-head">
      <span></span>
      <span class="flex gap-3 min-w-0">${col('title', 'Title')}${col('artist', 'Artist')}</span>
      ${col('album', 'Album', 'tl-md')}
      ${col('year', 'Year', 'tl-md')}
      ${col(dateCol[0], dateCol[1], 'tl-xl')}
      ${col('plays', 'Plays', 'tl-xl justify-self-end')}
      ${col('quality', 'Quality', 'tl-xl')}
      ${col('duration', 'Time', 'justify-self-end')}
    </div>`;
}

function _tlRowHtml(t, i) {
  const art = t.art_hash
    ? `<img alt="" src="/art/${esc(t.art_hash)}-300.jpg" loading="lazy" class="w-10 h-10 rounded object-cover">`
    : '<div class="w-10 h-10 rounded bg-surface-low flex items-center justify-center"><i class="bi bi-vinyl text-outline-v"></i></div>';
  const date = trackSort === 'played' ? t.last_played : t.added;
  return `
    <div class="tl-row tl-track" data-track-id="${t.id}" data-album="${t.album_id}" data-on-click="playTrackList(${i})" title="Play from this track">
      ${art}
      <div class="min-w-0">
        <p ${rowKey([t.title, t.artist].filter(Boolean).join(', '))} data-slide class="text-sm text-on-surface truncate">${esc(t.title)}</p>
        <p class="text-xs text-on-surface-v truncate">${esc(t.artist)}<span class="tl-sm-only">${t.artist ? ' · ' : ''}${esc(t.album)}</span></p>
      </div>
      <span class="tl-md text-sm text-on-surface-v truncate">${albumLink(t)}</span>
      <span class="tl-md text-xs text-outline tabular-nums">${t.year || ''}</span>
      <span class="tl-xl text-xs text-outline tabular-nums truncate">${_shortDate(date)}</span>
      <span class="tl-xl text-xs text-outline tabular-nums text-right">${t.plays || ''}</span>
      <span class="tl-xl text-2xs font-label text-outline uppercase tracking-wider truncate">${esc(_quality(t))}</span>
      <span class="flex items-center justify-end gap-1">
        <span class="track-actions" data-on-click="event.stopPropagation()">
          ${heartButton('track', t.id, !!t.liked, '', t.title)}
          ${Playlists.trackButtons(t.id)}
        </span>
        <span class="font-label text-xs text-outline tabular-nums w-12 text-right">${fmtDuration(t.duration)}</span>
      </span>
    </div>`;
}

function _drawTrackList() {
  const box = document.getElementById('browse-body');
  const count = _tl.loaded ? `${_tl.total.toLocaleString()} track${_tl.total === 1 ? '' : 's'}` : '';
  const empty = _tl.loaded && !_tl.total ? `<p class="text-sm text-outline py-6">No track matches “${esc(_filterText())}”.</p>` : '';
  Keys.keep(box, () => { box.innerHTML = `
    <div class="flex items-baseline gap-3 mb-4">
      <h2 class="font-headline font-bold text-3xl text-on-surface">Tracks</h2>
      <span class="font-label text-xs text-outline uppercase tracking-widest">${count}</span>
      ${_tl.tracks.length ? '<button class="ml-auto btn-ghost-new" data-on-click="playTrackList(0)"><i class="bi bi-play-fill"></i> Play</button>' : ''}
    </div>
    <div class="tl" data-rows data-key="${esc(_tl.key)}">${_tl.tracks.length ? _tlHeaderHtml() : ''}${_tl.tracks.map(_tlRowHtml).join('')}</div>
    ${empty}<div id="tl-end">${_tlEndHtml()}</div>`; });
  _watchTrackEnd();
}

const _tlEndHtml = () => (_tl.failed ? moreFailedHtml('_loadTrackPage()') : !_tl.loaded || _tl.tracks.length < _tl.total
  ? '<div id="tl-more" class="text-center py-8"><div class="inline-block w-6 h-6 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></div></div>' : '');

/** The page that came goes behind the rows that are there: thousands drawn again with each one is what a phone waited for. False when the list on
 *  the page is another one. */
function _addTrackRows(had) {
  const list = document.querySelector('#browse-body .tl');
  if (!list || list.dataset.key !== _tl.key || list.querySelectorAll('.tl-track').length !== had) return false;
  list.insertAdjacentHTML('beforeend', _tl.tracks.slice(had).map((t, i) => _tlRowHtml(t, had + i)).join(''));
  document.getElementById('tl-end').innerHTML = _tlEndHtml();
  _watchTrackEnd();
  return true;
}

function _watchTrackEnd() {
  _tlObserver?.disconnect();
  const more = document.getElementById('tl-more');
  if (more && _tl.loaded) {
    _tlObserver = new IntersectionObserver(es => { if (es.some(e => e.isIntersecting)) _loadTrackPage(); }, { rootMargin: '800px' });
    _tlObserver.observe(more);
  }
}

/** Plays the list in its current order from track `i` (the next 500 tracks). */
function playTrackList(i) {
  const ids = _tl.tracks.slice(i, i + 500).map(t => t.id);
  if (ids.length) playerCommand('play', { track_ids: ids, index: 0 });
}

Acts.add({ _loadTrackPage, clearFilter, goBrowse, onFilterInput, onSortChange, playTrackList, setTrackSort, toggleTrackDir });
