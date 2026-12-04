// ─────────────────────────────────────────────────────────────────
//  PLAYER: renderer picker, play commands, now-playing bar
//  The server owns the queue and talks to the renderer; the browser only sends commands and polls state.
// ─────────────────────────────────────────────────────────────────

let playerState = null;
let _playerPoll = null;
let _rendererPoll = null;
let _seeking = false;

// ── renderer picker ──────────────────────────────────────

function _rendererLabel() {
  const r = playerState?.renderer;
  const el = document.getElementById('renderer-name');
  if (el) el.textContent = r ? r.name : 'Choose a device';
  document.getElementById('renderer-btn')?.classList.toggle('text-primary', !!r);
}

function _rendererListHtml(s) {
  if (!s.renderers.length) {
    return `<div class="text-center py-8 text-outline">
      <i class="bi bi-speaker text-4xl text-outline-v block mb-3"></i>
      <p>${s.searching ? 'Looking for Cambridge devices on your network…' : 'No device found.'}</p>
      ${s.filter ? `<p class="text-xs mt-2">Showing devices matching “${esc(s.filter)}”.</p>` : ''}
    </div>`;
  }
  return s.renderers.map(r => `
    <button class="w-full flex items-center gap-3 px-3 py-3 rounded-lg text-left transition-colors ${r.selected ? 'bg-surface-high' : 'hover:bg-surface-high/60'}"
            onclick="selectRenderer('${esc(r.udn)}')">
      <i class="bi ${r.selected ? 'bi-speaker-fill text-primary' : 'bi-speaker text-outline'} text-xl"></i>
      <span class="flex-1 min-w-0">
        <span class="block text-sm text-on-surface truncate">${esc(r.name)}</span>
        <span class="block text-xs text-outline truncate">${esc(r.manufacturer)} ${esc(r.model)} · ${esc(r.host)}</span>
      </span>
      ${r.selected ? '<i class="bi bi-check2 text-primary"></i>' : ''}
    </button>`).join('');
}

async function _refreshRendererList() {
  try {
    const s = await apiGet('/api/renderers');
    const list = document.getElementById('renderer-list');
    const html = _rendererListHtml(s);
    // only redraw on change: a redraw under the pointer would swallow the click
    if (list.dataset.html !== html) {
      list.dataset.html = html;
      list.innerHTML = html;
    }
    const btn = document.getElementById('renderer-search');
    btn.disabled = s.searching;
    btn.innerHTML = s.searching
      ? '<span class="inline-block w-3 h-3 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></span> Searching…'
      : '<i class="bi bi-arrow-repeat"></i> Search again';
    clearTimeout(_rendererPoll);
    if (AppModal.getInstance('renderer-modal')) _rendererPoll = setTimeout(_refreshRendererList, s.searching ? 1000 : 4000);
  } catch (e) {
    document.getElementById('renderer-list').innerHTML = '<p class="text-danger text-sm py-4">Could not load devices.</p>';
  }
}

function openRendererPicker() {
  AppModal.show('renderer-modal');
  _refreshRendererList();
}

async function searchRenderers() {
  await apiPost('/api/renderers/search');
  _refreshRendererList();
}

async function selectRenderer(udn) {
  try {
    _applyState(await apiPost('/api/renderers/select', { udn }));
    AppModal.hide('renderer-modal');
    toast(`${playerState.renderer.name} selected`, 'success');
  } catch (e) {
    toast('Could not select this device', 'error');
  }
}

// ── commands ─────────────────────────────────────────────

async function playerCommand(cmd, body = {}) {
  if (!playerState?.renderer && cmd === 'play') {
    openRendererPicker();
    toast('Choose a device first');
    return;
  }
  try {
    const r = await fetch(`/api/player/${cmd}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    });
    const s = await r.json();
    if (s.error && !r.ok) toast(s.error, 'error');
    _applyState(s);
  } catch (e) {
    toast('The player did not respond', 'error');
  }
  _schedulePoll(600);
}

function playAlbum(albumId, index = 0) {
  playerCommand('play', { album_id: albumId, index });
}

function togglePlay() {
  if (!playerState) return;
  playerCommand(playerState.playing ? 'pause' : 'resume');
}

function seekTo(event) {
  const s = playerState;
  if (!s?.track?.duration) return;
  const bar = event.currentTarget.getBoundingClientRect();
  const ratio = Math.min(1, Math.max(0, (event.clientX - bar.left) / bar.width));
  _seeking = true;
  playerCommand('seek', { position: Math.round(ratio * s.track.duration) }).finally(() => { _seeking = false; });
}

let _volumeTimer = null;
function setVolume(v) {
  clearTimeout(_volumeTimer);
  _volumeTimer = setTimeout(() => playerCommand('volume', { volume: Number(v) }), 200);
}

// ── now-playing bar ──────────────────────────────────────

function _applyState(s) {
  if (!s || s.renderer === undefined) return;
  playerState = s;
  _rendererLabel();
  const bar = document.getElementById('now-playing');
  const t = s.track;
  const visible = !!(s.renderer && (t || s.external));
  bar.classList.toggle('hidden', !visible);
  document.body.classList.toggle('has-now-playing', visible);
  if (!visible) return;

  const art = document.getElementById('np-art');
  const src = t && t.art_hash ? `/art/${t.art_hash}-300.jpg` : '';
  if (art.dataset.src !== src) {
    art.dataset.src = src;
    art.innerHTML = src ? `<img src="${esc(src)}" class="w-full h-full object-cover">` : '<i class="bi bi-vinyl text-xl text-outline-v"></i>';
  }
  document.getElementById('np-title').textContent = t ? t.title : 'Playing from another source';
  document.getElementById('np-artist').textContent = t ? `${t.artist} · ${t.album}` : s.renderer.name;
  document.getElementById('np-art').onclick = t ? () => showAlbum(t.album_id) : null;

  const dur = t?.duration || 0;
  if (!_seeking) document.getElementById('np-progress').style.width = dur ? `${Math.min(100, (s.position / dur) * 100)}%` : '0%';
  document.getElementById('np-time').textContent = t ? `${fmtDuration(s.position)} / ${fmtDuration(dur)}` : '';
  document.getElementById('np-play').innerHTML = `<i class="bi ${s.playing ? 'bi-pause-fill' : 'bi-play-fill'} text-2xl"></i>`;
  document.getElementById('np-prev').disabled = !t;
  document.getElementById('np-next').disabled = !s.has_next;

  const vol = document.getElementById('np-volume');
  const volWrap = document.getElementById('np-volume-wrap');
  // keep 'hidden' (phones) and only allow the desktop layout when the device has a volume
  volWrap.classList.toggle('md:flex', !!s.can_volume && s.volume !== null);
  if (s.volume !== null && document.activeElement !== vol) vol.value = s.volume;

  _markCurrentTrack();
}

/** Highlight the playing track in an open album page. */
function _markCurrentTrack() {
  const id = playerState?.track?.id;
  document.querySelectorAll('.track-row[data-track-id]').forEach(row => {
    row.classList.toggle('track-current', Number(row.dataset.trackId) === id);
  });
}

async function pollPlayer() {
  try {
    _applyState(await apiGet('/api/player'));
  } catch (e) { /* offline: keep the last state */ }
  _schedulePoll(playerState?.playing ? 1000 : 4000);
}

function _schedulePoll(ms) {
  clearTimeout(_playerPoll);
  _playerPoll = setTimeout(pollPlayer, ms);
}
