// ─────────────────────────────────────────────────────────────────
//  ALBUM DETAIL: modal with cover, tags and tracklist (More'Wax detail pattern)
// ─────────────────────────────────────────────────────────────────

let _detailList = [];
let _detailIndex = 0;

function _chip(text) {
  return `<span class="bg-surface-high/60 px-2.5 py-0.5 text-xs font-label rounded-full text-on-surface-v">${esc(text)}</span>`;
}

// the disc's own album tag, when it says more than the album title ("Karmacoma" in "Singles 90/98"; not "Anthology [CD2]")
function _discTitle(discTitle, albumTitle) {
  const norm = x => (x || '').toLowerCase().replace(/[\s\-_,.]*[(\[]?\s*(cd|disc|disk|disque)\s*\d+\s*[)\]]?\s*$/i, '').replace(/\W+/g, ' ').trim();
  return discTitle && norm(discTitle) && norm(discTitle) !== norm(albumTitle) ? discTitle : '';
}

function _discCount(album) {
  return new Set((album.tracks || []).map(t => t.disc_no || 0)).size;
}

function _tracklistHtml(album) {
  const discs = new Set(album.tracks.map(t => t.disc_no || 0));
  const multiDisc = discs.size > 1;
  let lastDisc = null;
  const various = album.artist === 'Various Artists' || album.tracks.some(t => t.artist && t.artist !== album.artist);
  return album.tracks.map((t, i) => {
    let header = '';
    if (multiDisc && t.disc_no !== lastDisc) {
      lastDisc = t.disc_no;
      const own = _discTitle(t.disc_title, album.title);  // a box set: each disc keeps its own title
      header = `<div class="pt-4 pb-1 font-label text-[10px] uppercase tracking-[0.15em] text-primary">Disc ${t.disc_no || '?'}${own ? ` <span class="text-on-surface-v normal-case tracking-normal text-xs font-body ml-1">${esc(own)}</span>` : ''}</div>`;
    }
    return `${header}
      <div class="track-row track-playable" data-track-id="${t.id}" onclick="playAlbum(${album.id}, ${i})" title="Play from here">
        <span class="font-label text-xs text-outline text-right tabular-nums"><span class="track-no">${t.track_no || ''}</span><i class="bi bi-play-fill track-play"></i></span>
        <div class="min-w-0">
          <p class="text-sm text-on-surface truncate">${esc(t.title)}</p>
          ${various && t.artist ? `<p class="text-xs text-on-surface-v truncate">${esc(t.artist)}</p>` : ''}
        </div>
        <span class="flex items-center gap-2">
          <span class="track-actions" onclick="event.stopPropagation()">
            <button class="track-action" onclick="queueTracks([${t.id}], 'next')" title="Play next"><i class="bi bi-arrow-return-right"></i></button>
            <button class="track-action" onclick="queueTracks([${t.id}], 'end')" title="Add to queue"><i class="bi bi-plus-lg"></i></button>
          </span>
          ${t.plays ? `<span class="font-label text-[10px] text-outline tabular-nums" title="Plays">${t.plays}×</span>` : ''}
          <span onclick="event.stopPropagation()">${heartButton('track', t.id, t.liked)}</span>
          <span class="font-label text-xs text-outline tabular-nums">${fmtDuration(t.duration)}</span>
        </span>
      </div>`;
  }).join('');
}

function _renderAlbumBody(album) {
  const cover = artUrl(album, 800);
  const coverHtml = cover
    ? `<div class="relative group"><img src="${esc(cover)}" class="w-full max-h-[50vh] object-contain bg-black sm:max-h-[340px]" onerror="this.style.display='none'">
        <button class="cover-edit-btn" onclick="openCoverPicker()" title="Choose another cover"><i class="bi bi-image"></i> Change cover</button></div>`
    : `<div class="w-full h-44 bg-surface-high flex flex-col gap-3 items-center justify-center text-outline-v"><i class="bi bi-vinyl text-5xl"></i>
        <button class="btn-ghost-new" onclick="openCoverPicker()"><i class="bi bi-image"></i> Find a cover</button></div>`;
  const prev = _detailIndex > 0;
  const next = _detailIndex < _detailList.length - 1;

  document.getElementById('detail-body').innerHTML = `
    <div class="sticky top-0 z-10 flex justify-between items-center px-3 py-2 pointer-events-none" style="margin-bottom:-48px">
      <div class="flex items-center gap-1.5 mr-auto pointer-events-auto">
        <button class="hidden sm:flex detail-overlay-btn" onclick="_navigateAlbum(-1)" ${prev ? '' : 'disabled'} title="Previous"><i class="bi bi-chevron-left text-sm"></i></button>
        <button class="hidden sm:flex detail-overlay-btn" onclick="_navigateAlbum(1)" ${next ? '' : 'disabled'} title="Next"><i class="bi bi-chevron-right text-sm"></i></button>
      </div>
      <button data-dismiss="modal" class="detail-overlay-btn pointer-events-auto" aria-label="Close"><i class="bi bi-x-lg text-sm"></i></button>
    </div>
    <div class="detail-panel">
      ${coverHtml}
      <div class="p-4 pb-6 space-y-4">
        <div class="overflow-hidden">
          <h3 class="font-headline font-bold text-2xl sm:text-3xl text-on-surface tracking-tight leading-tight line-clamp-2 break-words">${esc(album.title)}</h3>
          <p class="font-headline italic text-lg text-on-surface-v mt-1 truncate">${esc(album.artist)}</p>
        </div>
        <div class="flex flex-wrap items-center gap-2">
          <button class="btn-primary-new" onclick="playAlbum(${album.id}, 0)"><i class="bi bi-play-fill text-lg"></i> Play</button>
          <button class="btn-ghost-new" onclick="queueAlbum(${album.id}, 'next')" title="Play after the current track"><i class="bi bi-arrow-return-right"></i> Play next</button>
          <button class="btn-ghost-new" onclick="queueAlbum(${album.id}, 'end')" title="Add to the end of the queue"><i class="bi bi-plus-lg"></i> Add to queue</button>
          ${heartButton('album', album.id, album.liked, 'text-xl')}
          <span class="text-xs text-outline truncate">${playerState?.renderer ? `on ${esc(playerState.renderer.name)}` : 'choose a device first'}</span>
        </div>
        <div class="flex flex-wrap gap-1.5">
          ${album.year ? _chip(album.year) : ''}
          ${album.format ? _chip(album.format) : ''}
          ${_discCount(album) > 1 ? _chip(`${_discCount(album)} discs`) : ''}
          ${_chip(`${album.track_count} tracks`)}
          ${_chip(fmtLength(album.duration))}
          ${album.genre ? `<span class="border border-outline-v/30 px-2.5 py-0.5 text-xs font-label rounded-full text-outline">${esc(album.genre)}</span>` : ''}
          ${album.plays ? _chip(`${album.plays} plays`) : ''}
        </div>
        ${_tagEditorHtml(album)}
        <div class="bg-surface-low rounded-lg px-3 py-1">${_tracklistHtml(album)}</div>
        <div id="album-info">${_albumInfoHtml(album)}</div>
        <div class="flex items-start gap-2 bg-surface-low rounded-lg px-3 py-2">
          <i class="bi bi-folder2-open text-primary mt-0.5 shrink-0"></i>
          <span class="flex-1 min-w-0 font-mono text-xs text-on-surface-v break-all select-all" id="album-path">${esc(album.path)}</span>
          <button class="shrink-0 text-outline hover:text-primary transition-colors" onclick="copyAlbumPath()" title="Copy the folder path">
            <i class="bi bi-clipboard text-sm"></i>
          </button>
        </div>
      </div>
    </div>`;
  document.getElementById('detail-body').scrollTop = 0;
  if (typeof _markCurrentTrack === 'function') _markCurrentTrack();
}

// ── about this album (MusicBrainz + Wikipedia, fetched by the server after scans) ──

function _paragraphs(text) {
  return text.split(/\n{1,}/).map(p => p.trim()).filter(Boolean).map(p => `<p>${esc(p)}</p>`).join('');
}

function _albumInfoHtml(album) {
  const info = album.info;
  const refresh = `<button class="text-xs text-outline hover:text-primary transition-colors" onclick="refreshAlbumInfo(${album.id}, this)" title="Look this album up again online">
    <i class="bi bi-arrow-repeat"></i> Refresh info</button>`;
  if (!info) {
    return `<div class="flex items-center justify-between text-xs text-outline"><span><i class="bi bi-hourglass-split mr-1"></i>Album info not fetched yet.</span>${refresh}</div>`;
  }
  if (info.status !== 'found') {
    const why = info.status === 'error' ? 'Could not reach the online sources; it will be retried.' : 'No information found online for this album.';
    return `<div class="flex items-center justify-between text-xs text-outline"><span>${why}</span>${refresh}</div>`;
  }
  const facts = [];
  if (info.first_release_date) facts.push(`Released ${esc(info.first_release_date)}`);
  if (info.primary_type) facts.push(esc(info.primary_type));
  const genres = (info.genres || []).map(g => `<span class="border border-outline-v/30 px-2.5 py-0.5 text-xs font-label rounded-full text-outline">${esc(g)}</span>`).join('');
  const sections = (info.sections || []).map(s => `
    <details class="about-section"><summary>${esc(s.title)}</summary><div class="about-text">${_paragraphs(s.text)}</div></details>`).join('');
  const links = (info.links || []).map(l => `<a href="${esc(l.url)}" target="_blank" rel="noopener" class="about-link">${esc(l.type)} <i class="bi bi-box-arrow-up-right"></i></a>`).join('');
  const source = info.wikipedia_url
    ? `Text from <a href="${esc(info.wikipedia_url)}" target="_blank" rel="noopener" class="underline hover:text-primary">Wikipedia${info.wikipedia_lang && info.wikipedia_lang !== 'en' ? ` (${esc(info.wikipedia_lang)})` : ''}</a>,
       <a href="https://creativecommons.org/licenses/by-sa/4.0/" target="_blank" rel="noopener" class="underline hover:text-primary">CC BY-SA 4.0</a>. Album data from MusicBrainz.`
    : 'Album data from MusicBrainz. No Wikipedia article found.';
  return `
    <section class="space-y-3 pt-2">
      <div class="flex items-baseline justify-between gap-3">
        <h4 class="font-headline font-bold text-xl text-on-surface">About this album</h4>
        ${refresh}
      </div>
      ${facts.length ? `<p class="font-label text-xs text-outline uppercase tracking-widest">${facts.join(' · ')}</p>` : ''}
      ${genres ? `<div class="flex flex-wrap gap-1.5">${genres}</div>` : ''}
      ${info.lead ? `<div class="about-text">${_paragraphs(info.lead)}</div>` : ''}
      ${sections}
      ${links ? `<div class="flex flex-wrap gap-2 pt-1">${links}</div>` : ''}
      <p class="text-[11px] text-outline-v">${source}</p>
    </section>`;
}

async function refreshAlbumInfo(albumId, btn) {
  btn.disabled = true;
  btn.innerHTML = '<span class="inline-block w-3 h-3 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></span> Looking up…';
  try {
    const album = await apiPost(`/api/albums/${albumId}/info/refresh`);
    if (_currentAlbum && _currentAlbum.id === albumId) {
      _currentAlbum = album;
      document.getElementById('album-info').innerHTML = _albumInfoHtml(album);
    }
  } catch (e) {
    toast('Could not look the album up', 'error');
    btn.disabled = false;
  }
}

// ── likes and tags ───────────────────────────────────────

function heartButton(kind, id, liked, size = '') {
  return `<button class="heart-btn ${liked ? 'liked' : ''}" data-like="${kind}:${id}" onclick="toggleLike('${kind}', ${id}, this)" title="${liked ? 'Unlike' : 'Like'}">
    <i class="bi ${liked ? 'bi-heart-fill' : 'bi-heart'} ${size}"></i></button>`;
}

async function toggleLike(kind, id, btn) {
  const liked = !btn.classList.contains('liked');
  try {
    await apiPost('/api/like', { kind, id, liked });
  } catch (e) {
    toast('Could not save the like', 'error');
    return;
  }
  // every heart for this item on screen (album page, track rows, search results, now-playing bar)
  document.querySelectorAll(`[data-like="${kind}:${id}"]`).forEach(b => {
    b.classList.toggle('liked', liked);
    b.title = liked ? 'Unlike' : 'Like';
    const i = b.querySelector('i');
    i.classList.toggle('bi-heart-fill', liked);
    i.classList.toggle('bi-heart', !liked);
  });
  if (kind === 'album') {
    const a = albums.find(x => x.id === id);
    if (a) a.liked = liked;
  }
  if (typeof onLikesChanged === 'function') onLikesChanged();
}

function _tagEditorHtml(album) {
  const chips = album.tags.map(t => `
    <span class="tag-chip">${esc(t)}<button data-tag="${esc(t)}" onclick="removeAlbumTag(${album.id}, this.dataset.tag)" title="Remove tag"><i class="bi bi-x"></i></button></span>`).join('');
  return `
    <div class="flex flex-wrap items-center gap-1.5" id="album-tags" data-album-id="${album.id}">
      <i class="bi bi-tags text-outline mr-1"></i>
      ${chips}
      <input class="tag-input" list="tag-suggestions" placeholder="${album.tags.length ? 'Add a tag' : 'Add a tag (e.g. late night)'}"
             onkeydown="if(event.key==='Enter'&&this.value.trim()){addAlbumTag(${album.id}, this.value);this.value=''}">
    </div>`;
}

let _currentAlbum = null;

async function _saveAlbumTags(albumId, tags) {
  try {
    const album = await apiPost(`/api/albums/${albumId}/tags`, { tags });
    _currentAlbum = album;
    const a = albums.find(x => x.id === albumId);
    if (a) a.tags = album.tags;
    document.getElementById('album-tags').outerHTML = _tagEditorHtml(album);
    document.querySelector('#album-tags .tag-input')?.focus();
    if (typeof loadTags === 'function') loadTags();
  } catch (e) {
    toast('Could not save the tags', 'error');
  }
}

function addAlbumTag(albumId, tag) {
  const tags = [...(_currentAlbum?.tags || []), tag.trim()];
  _saveAlbumTags(albumId, tags);
}

function removeAlbumTag(albumId, tag) {
  _saveAlbumTags(albumId, (_currentAlbum?.tags || []).filter(t => t !== tag));
}

async function copyAlbumPath() {
  const text = document.getElementById('album-path')?.textContent || '';
  try {
    await navigator.clipboard.writeText(text);
    toast('Folder path copied', 'success');
  } catch (e) {
    // clipboard API needs HTTPS or localhost: fall back to selecting the text
    const range = document.createRange();
    range.selectNodeContents(document.getElementById('album-path'));
    const sel = window.getSelection();
    sel.removeAllRanges();
    sel.addRange(range);
    toast('Path selected, copy it with the keyboard');
  }
}

let _showSeq = 0;

async function showAlbum(id) {
  const seq = ++_showSeq;
  _detailList = sortedFiltered();
  _detailIndex = Math.max(0, _detailList.findIndex(a => a.id === id));
  let album;
  try {
    album = await apiGet(`/api/albums/${id}`);
  } catch (e) {
    if (seq === _showSeq) toast('Album not found', 'error');
    return;
  }
  if (seq !== _showSeq) return;  // paging fast: only the last album asked for is shown
  _currentAlbum = album;
  _renderAlbumBody(album);
  if (location.hash !== `#album/${id}`) history.replaceState(null, '', `#album/${id}`);
  if (!AppModal.getInstance('detail-modal')) AppModal.show('detail-modal');
}

function _navigateAlbum(delta) {
  const next = _detailList[_detailIndex + delta];
  if (next) showAlbum(next.id);
}

document.addEventListener('keydown', e => {
  if (!AppModal.getInstance('detail-modal') || AppModal.top() !== 'detail-modal') return;
  // arrows move the cursor in a text field, and seek on the focused seek bar: not the album
  if (e.target.closest?.('input, textarea, select, [role="slider"]')) return;
  if (e.key === 'ArrowLeft') _navigateAlbum(-1);
  if (e.key === 'ArrowRight') _navigateAlbum(1);
});

document.getElementById('detail-modal').addEventListener('modal:hidden', () => {
  if (location.hash.startsWith('#album/')) history.replaceState(null, '', '#library');
});
