// ─────────────────────────────────────────────────────────────────
//  COVER PICKER: every cover we can find for one album, pick one
//  (the album's files, MusicBrainz / Cover Art Archive, Apple, Deezer, and Discogs once a token is set), or send your own
// ─────────────────────────────────────────────────────────────────

const COVER_SOURCES = [
  { id: 'files' },
  { id: 'musicbrainz', name: 'MusicBrainz' },
  { id: 'apple', name: 'Apple' },
  { id: 'deezer', name: 'Deezer' },
  { id: 'discogs', name: 'Discogs' },
];
const _coverSourceName = s => s.name || say('covers.files');
let _coverAlbum = null;
let _coverSeq = 0;
let _coverFound = {};  // source -> candidates of the last search

function openCoverPicker() {
  if (!_currentAlbum) return;
  _coverAlbum = _currentAlbum;
  document.getElementById('cover-query').value = '';
  document.getElementById('cover-album').textContent = `${_coverAlbum.artist} · ${_coverAlbum.title}`;
  _coverResetButton();
  AppModal.show('cover-modal');
  searchCovers();
}

function _coverResetButton() {
  const btn = document.getElementById('cover-reset');
  const src = _coverAlbum.cover_source;
  btn.classList.toggle('hidden', !src || src === 'files');
  document.getElementById('cover-current').textContent = !src ? ''
    : src === 'files' ? say('covers.chosen_files')
    : src === 'upload' ? say('covers.own')
    : say('covers.from', { name: COVER_SOURCES.find(s => s.id === src)?.name || src });
}

function searchCovers() {
  const seq = ++_coverSeq;
  const q = document.getElementById('cover-query').value.trim();
  _coverFound = {};
  const box = document.getElementById('cover-results');
  const sources = COVER_SOURCES.filter(s => !(q && s.id === 'files') && (s.id !== 'discogs' || _coverAlbum.discogs_covers));
  box.innerHTML = sources.map(s => `
    <section>
      <h4 class="font-label text-2xs uppercase tracking-[0.12em] font-bold text-outline mb-2">${esc(_coverSourceName(s))}</h4>
      <div id="cover-src-${s.id}" class="cover-grid">
        <div class="col-span-full text-xs text-outline flex items-center gap-2 py-3">
          <span class="inline-block w-3 h-3 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></span> ${esc(say('setup.searching_short'))}
        </div>
      </div>
    </section>`).join('');
  for (const s of sources) {
    const params = new URLSearchParams({ source: s.id });
    if (q) params.set('q', q);
    apiGet(`/api/albums/${_coverAlbum.id}/covers?${params}`)
      .then(r => { if (seq === _coverSeq) _renderCoverSource(s.id, r.candidates || [], r.error); })
      .catch(() => { if (seq === _coverSeq) _renderCoverSource(s.id, [], say('covers.not_reachable')); });
  }
}

function _renderCoverSource(source, list, error) {
  _coverFound[source] = list;
  const el = document.getElementById(`cover-src-${source}`);
  if (!el) return;
  if (!list.length) {
    el.innerHTML = `<p class="col-span-full text-xs text-outline-v py-2">${esc(error ? (source === 'discogs' ? error : say('covers.not_now')) : say(source === 'files' ? 'covers.none_in_files' : 'titles.nothing'))}</p>`;
    return;
  }
  const use = esc(say('covers.use'));
  el.innerHTML = list.map((c, i) => {
    const thumb = c.digest ? c.thumb : `/api/covers/image?u=${encodeURIComponent(c.thumb)}`;
    const current = c.digest && c.digest === _coverAlbum.art_hash;
    return `
      <button class="cover-choice ${current ? 'current' : ''}" data-on-click="chooseCover('${source}', ${i}, this)" title="${use}">
        <span class="cover-thumb"><img alt="" src="${esc(thumb)}" loading="lazy" data-broken="choice"></span>
        <span class="block text-xs text-on-surface truncate mt-1">${esc(c.label || '')}</span>
        <span class="block text-3xs text-outline truncate">${esc(c.detail || '')}</span>
      </button>`;
  }).join('') + (source === 'discogs' ? discogsCredit(_coverAlbum.discogs_url) : '');
}

async function chooseCover(source, index, btn) {
  const c = _coverFound[source]?.[index];
  const mine = _coverAlbum;
  if (!c || !mine) return;
  document.querySelectorAll('.cover-choice').forEach(b => b.disabled = true);
  btn.classList.add('busy');
  try {
    const album = await apiPost(`/api/albums/${_coverAlbum.id}/cover`, c.digest ? { digest: c.digest } : { url: c.url, source });
    _coverApplied(album);
    if (_coverAlbum === mine) AppModal.hide('cover-modal');  // else open for another album by now
    toast(say('covers.updated'));
  } catch (e) {
    toast(say('covers.not_used'), 'error');
    document.querySelectorAll('.cover-choice').forEach(b => b.disabled = false);
    btn.classList.remove('busy');
  }
}

const COVER_MAX_BYTES = 15 * 1024 * 1024;  // as the server (server/covers.py)

/** A picture of the owner's, sent to the server as it is: it makes the covers from it. */
async function uploadCover(input) {
  const file = input.files[0];
  input.value = '';  // the same file can be chosen again
  const mine = _coverAlbum;
  if (!file || !_coverAlbum) return;
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)) {
    toast(say('covers.kinds'), 'error');
    return;
  }
  if (file.size > COVER_MAX_BYTES) {
    toast(say('covers.too_big'), 'error');
    return;
  }
  const btn = document.getElementById('cover-own');
  btn.disabled = true;
  try {
    const r = await fetch(`/api/albums/${_coverAlbum.id}/cover/upload`, { method: 'POST', headers: waxHeaders({ 'Content-Type': file.type }), body: file });
    const album = await r.json().catch(() => ({}));
    if (!r.ok) throw new Error(album.error || say('covers.own_not_used'));
    _coverApplied(album);
    if (_coverAlbum === mine) AppModal.hide('cover-modal');  // else open for another album by now
    toast(say('covers.updated'));
  } catch (e) {
    toast(e instanceof TypeError ? failureText(e) : e.message, 'error');
  }
  btn.disabled = false;
}

async function resetCover() {
  const mine = _coverAlbum;
  if (!mine) return;
  try {
    const album = await apiPost(`/api/albums/${_coverAlbum.id}/cover/reset`);
    _coverApplied(album);
    if (_coverAlbum === mine) AppModal.hide('cover-modal');  // else open for another album by now
    toast(say(album.art_hash ? 'covers.to_files' : 'covers.removed'));
  } catch (e) {
    toast(say('covers.not_reset'), 'error');
  }
}

function _coverApplied(album) {
  AlbumEdit.coverChanged(album);
  const a = albums.find(x => x.id === album.id);
  if (a) {
    a.art_hash = album.art_hash;
    _albumsJson = '';  // the next poll may redraw
    renderLibrary();
  }
  if (_currentAlbum && _currentAlbum.id === album.id) {
    _currentAlbum = album;
    _renderAlbumBody(album);
  }
}

Acts.add({ chooseCover, openCoverPicker, resetCover, searchCovers, uploadCover });
