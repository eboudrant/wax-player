// ─────────────────────────────────────────────────────────────────
//  SEARCH: tracks matching the filter box (server-side full-text search), shown above the album wall, or under the albums
//  when the text names an artist (library.js _placeAlbums)
// ─────────────────────────────────────────────────────────────────

let _searchTimer = null;
let _searchSeq = 0;
let _searchShowAll = false;
let _searchResults = [];

function searchTracks(text) {
  clearTimeout(_searchTimer);
  const q = (text || '').trim();
  if (q.length < 2) {
    ++_searchSeq;  // a search still in flight must not bring its results back after the box was cleared
    _searchResults = [];
    _renderTrackResults(q);
    return;
  }
  _searchTimer = setTimeout(async () => {
    const seq = ++_searchSeq;
    try {
      const r = await apiGet(`/api/search?q=${encodeURIComponent(q)}${tagFilter ? `&tag=${encodeURIComponent(tagFilter)}` : ''}${likedOnly ? '&liked=1' : ''}`);
      if (seq !== _searchSeq || browseMode !== 'albums') return;  // a newer search already answered, or another tab is open
      _searchResults = r.tracks;
      _searchShowAll = false;
      _renderTrackResults(q);
    } catch (e) {  // the albums are found without the server; the tracks on the page are of another search
      if (seq !== _searchSeq || browseMode !== 'albums') return;
      _searchResults = [];
      _renderTrackResults(q, true);
    }
  }, 200);
}

function _trackResultHtml(t) {
  const art = t.art_hash
    ? `<img alt="" src="/art/${esc(t.art_hash)}-300.jpg" loading="lazy" class="w-10 h-10 rounded object-cover">`
    : '<div class="w-10 h-10 rounded bg-surface-low flex items-center justify-center"><i class="bi bi-vinyl text-outline-v"></i></div>';
  return `
    <div class="queue-row track-row-search" data-track-id="${t.id}" data-on-click="playFromTrack(${t.album_id}, ${t.id})" title="Play the album from this track">
      ${art}
      <div class="min-w-0">
        <p ${rowKey([t.title, t.artist].filter(Boolean).join(', '))} data-slide class="text-sm text-on-surface truncate">${esc(t.title)}</p>
        <p class="text-xs text-on-surface-v truncate">${esc(t.artist)} · <span class="hover:text-primary" data-act="link" role="link" tabindex="0" data-on-click="event.stopPropagation();showAlbum(${t.album_id}, ${t.id})">${esc(t.album)}</span>${_discTitle(t.disc_name, t.album) ? ` · ${esc(t.disc_name)}` : ''}</p>
      </div>
      <div class="flex items-center gap-2">
        <span class="track-actions-always" data-on-click="event.stopPropagation()">
          ${heartButton('track', t.id, !!t.liked)}
          ${Playlists.trackButtons(t.id)}
        </span>
        <span class="font-label text-xs text-outline tabular-nums">${fmtDuration(t.duration)}</span>
      </div>
    </div>`;
}

function tracksAgain() { searchTracks(document.getElementById('filter-input').value); }

function showAllTracksFound() {
  _searchShowAll = true;
  _renderTrackResults(document.getElementById('filter-input').value.trim());
}

function _renderTrackResults(q, lost = false) {
  const box = document.getElementById('library-tracks');
  if (!q || q.length < 2) {
    box.classList.add('hidden');
    box.innerHTML = '';
    if (typeof _renderLikedTracks === 'function') _renderLikedTracks();
    return;
  }
  box.classList.remove('hidden');
  if (lost) {
    box.innerHTML = moreFailedHtml('tracksAgain()', 'The tracks');
    return;
  }
  if (!_searchResults.length) {
    box.innerHTML = `<p class="text-sm text-outline">No track matches “${esc(q)}”${chipsOn() ? ` in ${chipsOn()}` : ''}.</p>`;
    return;
  }
  const shown = _searchShowAll ? _searchResults : _searchResults.slice(0, 6);
  const more = _searchResults.length > shown.length
    ? `<button class="mt-2 text-sm text-primary hover:text-primary-dim" data-on-click="showAllTracksFound()">Show all ${_searchResults.length}${_searchResults.length >= 50 ? '+' : ''} tracks</button>`
    : '';
  box.innerHTML = `
    <div class="flex items-baseline gap-3 mb-3">
      <h3 class="font-headline font-bold text-2xl text-on-surface">Tracks</h3>
      <span class="font-label text-xs text-outline uppercase tracking-widest">${_searchResults.length}${_searchResults.length >= 50 ? '+' : ''}</span>
    </div>
    <div class="space-y-0.5" data-rows>${shown.map(_trackResultHtml).join('')}</div>
    ${more}
    <h3 class="albums-below font-headline font-bold text-2xl text-on-surface mt-10">Albums</h3>`;
}

Acts.add({ showAllTracksFound, tracksAgain });
