// ─────────────────────────────────────────────────────────────────
//  LIBRARY: cover grid / cover wall (card markup follows More'Wax collection cards)
// ─────────────────────────────────────────────────────────────────

let albums = [];
let sortMode = localStorage.getItem('wp.sort') || 'artist';
let viewMode = localStorage.getItem('wp.view') || 'grid';
let likedOnly = false;
let tagFilter = '';
let allTags = [];
let likedTracks = [];

let _albumsJson = '';
let _albumsLoaded = false;  // the first list of the page: nothing to announce

async function loadAlbums() {
  const list = await apiGet('/api/albums');
  const json = JSON.stringify(list);
  if (json !== _albumsJson) {  // the hourly rescan of an unchanged library does not redraw the wall
    const before = _albumsLoaded ? albums : null;
    if (typeof _playingAlbums !== 'undefined') _playingAlbums.clear();  // album ids may stand for other albums now
    _albumsLoaded = true;
    _albumsJson = json;
    albums = list;
    renderLibrary();
    Selection.refresh();
    if (before) _announceNewAlbums(before, list);
  }
  loadTags();
}

// ── new albums: a toast when music copied to the music folder shows up (server/scanner.py finds it) ──

const NEW_ALBUMS_ONE_BY_ONE = 3;  // more at once (a whole folder of music): one toast for all of them

/** Albums in a folder the library did not have before (not a regrouping: discs merged, a box set found). */
function _announceNewAlbums(before, after) {
  const sets = list => list.filter(a => a.set).map(a => `${a.id}:${a.discs}`).sort().join();
  if (sets(before) !== sets(after)) return;  // a set grouped, changed or taken apart (albumsets.js): no new music
  const ids = new Set(before.map(a => a.id));
  const folders = new Set(before.map(a => a.folder));
  const fresh = after.filter(a => !ids.has(a.id) && !folders.has(a.folder));
  if (!fresh.length) return;
  if (fresh.length > NEW_ALBUMS_ONE_BY_ONE) {
    actionToast({ label: 'New music', text: `${fresh.length} new albums`, sub: 'In the library, newest first', actions: [['Show', 'bi-sort-down', showRecentAlbums]] });
    return;
  }
  for (const a of fresh) {
    actionToast({
      cover: artUrl(a, 300),
      label: a.arriving ? 'New album, arriving' : 'New album',
      text: a.title,
      sub: a.artist,
      key: `album:${a.id}`,
      actions: [['Go to', 'bi-arrow-right', () => showAlbum(a.id)], ['Play', 'bi-play-fill', () => playAlbum(a.id, 0)]],
    });
  }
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
  } catch (e) {
    allTags = [];
  }
  document.getElementById('tag-suggestions').innerHTML = allTags.map(t => `<option value="${esc(t.tag)}">`).join('');
  if (tagFilter && !allTags.some(t => t.tag === tagFilter)) tagFilter = '';
  renderChips();
}

function renderChips() {
  const chip = (label, active, onclick, icon = '') =>
    `<button class="filter-chip ${active ? 'active' : ''}" onclick="${onclick}">${icon}${label}</button>`;
  const html = [
    chip('Liked', likedOnly, 'toggleLikedOnly()', `<i class="bi ${likedOnly ? 'bi-heart-fill' : 'bi-heart'}"></i>`),
    ...allTags.map(t => chip(`${esc(t.tag)} <span class="opacity-60">${t.count}</span>`, tagFilter === t.tag, `setTagFilter(this.dataset.tag)`)
      .replace('<button ', `<button data-tag="${esc(t.tag)}" `)),
  ];
  document.getElementById('library-chips').innerHTML = html.join('');
}

function setTagFilter(tag) {
  tagFilter = tagFilter === tag ? '' : tag;
  renderChips();
  renderLibrary();
}

async function toggleLikedOnly() {
  likedOnly = !likedOnly;
  renderChips();
  if (likedOnly) await loadLikedTracks();
  renderLibrary();
}

async function loadLikedTracks() {
  try {
    likedTracks = await apiGet('/api/liked/tracks');
  } catch (e) {
    likedTracks = [];
  }
}

function onLikesChanged() {
  if (likedOnly) loadLikedTracks().then(renderLibrary);
}

/** Liked tracks above the wall, when the Liked chip is on and no search is typed. */
function _renderLikedTracks() {
  const box = document.getElementById('library-tracks');
  const q = (document.getElementById('filter-input')?.value || '').trim();
  if (!likedOnly || q.length >= 2) return;
  box.classList.remove('hidden');
  box.innerHTML = likedTracks.length
    ? `<div class="flex items-baseline gap-3 mb-3">
        <h3 class="font-headline font-bold text-2xl text-on-surface">Liked tracks</h3>
        <span class="font-label text-xs text-outline uppercase tracking-widest">${likedTracks.length}</span>
        <button class="ml-auto btn-ghost-new" onclick="playerCommand('play', {track_ids: likedTracks.map(t => t.id)})"><i class="bi bi-play-fill"></i> Play all</button>
      </div>
      <div class="space-y-0.5">${likedTracks.map(_trackResultHtml).join('')}</div>
      <h3 class="font-headline font-bold text-2xl text-on-surface mt-10">Liked albums</h3>`
    : '<p class="text-sm text-outline mb-6">No liked track yet: use the heart on a track.</p><h3 class="font-headline font-bold text-2xl text-on-surface">Liked albums</h3>';
}

function setSort(mode) {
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

function sortedFiltered() {
  const q = (document.getElementById('filter-input')?.value || '').trim().toLowerCase();
  let items = albums;
  const place = typeof browseAlbumFilter === 'function' ? browseAlbumFilter() : null;
  if (place) {
    items = items.filter(place);  // a genre, tag or folder: the Albums tab chips do not apply
  } else {
    if (likedOnly) items = items.filter(a => a.liked);
    if (tagFilter) items = items.filter(a => a.tags.includes(tagFilter));
  }
  if (q && !browseIsList()) {
    const words = q.split(/\s+/);
    items = items.filter(a => {
      const hay = `${a.title} ${a.artist} ${a.genre} ${a.year || ''} ${a.format} ${a.folder} ${a.tags.join(' ')} ${(a.disc_names || []).map(d => d[1]).join(' ')}`.toLowerCase();
      return words.every(w => hay.includes(w));
    });
  }
  const sorters = {
    artist: (a, b) => _cmp(a.artist, b.artist) || (a.year - b.year) || _cmp(a.title, b.title),
    title: (a, b) => _cmp(a.title, b.title),
    year: (a, b) => (b.year - a.year) || _cmp(a.artist, b.artist),
    added: (a, b) => b.added_at - a.added_at,
  };
  return [...items].sort(sorters[sortMode] || sorters.artist);
}

function _coverHtml(a, cls) {
  const src = artUrl(a, 300);
  return src
    ? `<img src="${esc(src)}" loading="lazy" class="${cls}" onerror="this.parentElement.innerHTML='<i class=\\'bi bi-vinyl text-3xl text-outline-v\\'></i>'">`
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
  const words = (document.getElementById('filter-input')?.value || '').trim().toLowerCase().split(/\s+/).filter(Boolean);
  if (!a.disc_names || !words.length || browseIsList()) return '';
  const own = `${a.title} ${a.artist}`.toLowerCase();
  const missing = words.filter(w => !own.includes(w));
  const d = missing.length && a.disc_names.find(([, name]) => missing.every(w => name.toLowerCase().includes(w)));
  return d ? `Disc ${d[0]}: ${d[1]}` : '';
}

function albumCardHtml(a) {
  const disc = _foundDisc(a);
  return `
    <div class="flex flex-col gap-3 group cursor-pointer" data-album-id="${a.id}" onclick="Selection.tap(${a.id})" title="${esc(a.folder)}">
      <div class="select-on aspect-square bg-surface-low rounded-lg overflow-hidden relative shadow-2xl transition-transform duration-500 hover:scale-[1.02] flex items-center justify-center">
        ${_coverHtml(a, 'w-full h-full object-cover group-hover:scale-105 transition-transform duration-700')}
        ${arrivingBadge(a)}
      </div>
      <div class="flex flex-col gap-1">
        <h3 class="font-headline font-bold text-sm leading-tight text-on-surface truncate">${esc(a.title)}</h3>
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
    <div class="wall-card aspect-square" data-album-id="${a.id}" onclick="Selection.tap(${a.id})" title="${esc(a.folder)}">
      <div class="wall-card-inner">
        <div class="wall-card-front select-on flex items-center justify-center bg-surface-low relative">
          ${_coverHtml(a, 'w-full h-full object-cover')}
          ${arrivingBadge(a)}
        </div>
        <div class="wall-card-back">
          <p class="font-headline font-bold text-xs text-on-surface leading-tight text-center px-2 line-clamp-2">${esc(a.title)}</p>
          <p class="font-body text-3xs text-on-surface-v text-center px-2 truncate w-full mt-1">${esc(a.artist)}</p>
          ${a.year || a.discs > 1 ? `<span class="mt-2 text-4xs font-label uppercase tracking-widest text-outline">${[a.year || '', a.discs > 1 ? `${a.discs} discs` : ''].filter(Boolean).join(' · ')}</span>` : ''}
        </div>
      </div>
    </div>`;
}

function renderLibrary() {
  document.getElementById('loading').classList.add('hidden');
  const grid = document.getElementById('library-grid');
  if (!renderBrowseBody()) {  // a list of genres, tags or tracks, or a folder holding only folders
    grid.innerHTML = '';
    document.getElementById('library-tracks').classList.add('hidden');
    document.getElementById('library-empty').classList.toggle('hidden', !!albums.length || browseMode === 'tracks');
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

  const items = sortedFiltered();
  if (!albums.length) {
    grid.innerHTML = '';
    empty.classList.remove('hidden');
    return;
  }
  empty.classList.add('hidden');

  if (!items.length) {
    grid.className = '';
    grid.innerHTML = '<p class="text-sm text-outline">No album matches.</p>';
    return;
  }
  if (viewMode === 'wall') {
    grid.className = 'grid grid-cols-4 md:grid-cols-6 lg:grid-cols-[repeat(auto-fill,minmax(110px,1fr))] gap-1';
    grid.innerHTML = items.map(wallCardHtml).join('');
  } else {
    grid.className = 'grid grid-cols-2 md:grid-cols-3 lg:grid-cols-[repeat(auto-fill,minmax(190px,1fr))] gap-x-6 gap-y-12';
    grid.innerHTML = items.map(albumCardHtml).join('');
  }
  Selection.mark();
}
