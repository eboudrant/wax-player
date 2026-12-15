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
  const here = r && r.udn === BrowserPlayer.udn;
  const el = document.getElementById('renderer-name');
  if (el) el.textContent = here ? 'This browser' : r ? r.name : 'Choose a device';
  const btn = document.getElementById('renderer-btn');
  if (!btn) return;
  const icon = btn.querySelector('i');
  if (icon) icon.className = `bi ${here ? (BrowserPlayer.mobile ? 'bi-phone' : 'bi-laptop') : 'bi-speaker-fill'}`;
  const connected = !!r && !!playerState.connected;
  btn.classList.toggle('connected', connected);
  btn.classList.toggle('offline', !!r && !connected);
  btn.title = !r ? 'Choose the device to play on'
    : here ? 'Playing in this browser. Choose the device to play on'
    : connected ? `Connected to ${r.name}. Choose the device to play on`
    : playerState.standby ? `${r.name} is in standby. Choose the device to play on`
    : `${r.name} is not answering. Choose the device to play on`;
}

function _rendererRowHtml(selected, onclick, icon, title, sub) {
  return `
    <button class="w-full flex items-center gap-3 px-3 py-3 rounded-lg text-left transition-colors ${selected ? 'bg-surface-high' : 'hover:bg-surface-high/60'}"
            onclick="${onclick}">
      <i class="bi ${icon} ${selected ? 'text-primary' : 'text-outline'} text-xl"></i>
      <span class="flex-1 min-w-0">
        <span class="block text-sm text-on-surface truncate">${esc(title)}</span>
        <span class="block text-xs text-outline truncate">${esc(sub)}</span>
      </span>
      ${selected ? '<i class="bi bi-check2 text-primary"></i>' : ''}
    </button>`;
}

function _rendererListHtml(s) {
  // this browser first: always there, it needs no network device (server/browser.py)
  const mine = BrowserPlayer.udn;
  const here = _rendererRowHtml(s.selected === mine, 'selectThisBrowser()', BrowserPlayer.mobile ? 'bi-phone' : 'bi-laptop',
    'This browser', `${BrowserPlayer.name} · plays on this ${BrowserPlayer.mobile ? 'phone or tablet' : 'computer'}`);
  const devices = s.renderers.filter(r => r.udn !== mine);
  if (!devices.length) {
    return `${here}<div class="text-center py-6 text-outline">
      <i class="bi bi-speaker text-4xl text-outline-v block mb-3"></i>
      <p>${s.searching ? 'Looking for devices on your network…' : 'No network device found.'}</p>
      ${s.filter ? `<p class="text-xs mt-2">Showing devices matching “${esc(s.filter)}”.</p>` : ''}
    </div>`;
  }
  return here + devices.map(r => r.browser
    ? _rendererRowHtml(r.selected, `selectRenderer('${esc(r.udn)}')`, 'bi-window', r.name, 'A web browser on another screen')
    : `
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

async function selectThisBrowser() {
  const was = playerState;
  if (await BrowserPlayer.select()) {
    AppModal.hide('renderer-modal');
    toast(playerState?.playing ? 'Now playing in this browser' : 'This browser selected', 'success');
    _toastLeftBehind(was);
  }
}

/** The music did not come along (the device chosen was already playing): say where it still plays. */
function _toastLeftBehind(was) {
  if (!was?.playing || !was.renderer || was.zone === playerState?.zone || !playerState?.playing) return;
  if (playerState.track && was.track && playerState.track.id === was.track.id) return;
  const where = was.renderer.udn === BrowserPlayer.udn ? 'in this browser' : `on ${was.renderer.name}`;
  setTimeout(() => toast(`${playerState.renderer.name} was already playing: your music goes on ${where}`), 1200);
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
    const was = playerState;
    _applyState(await apiPost('/api/renderers/select', { udn }));
    AppModal.hide('renderer-modal');
    toast(playerState.playing ? `Now playing on ${playerState.renderer.name}` : `${playerState.renderer.name} selected`, 'success');
    _toastLeftBehind(was);
  } catch (e) {
    toast('Could not select this device', 'error');
  }
}

// ── commands ─────────────────────────────────────────────

// ── incognito: nothing played is recorded (history, plays, resume points) while it is on (server/player.py) ──

function _applyIncognito(on) {
  const b = document.getElementById('incognito-btn');
  if (!b || b.classList.contains('active') === on) return;
  b.classList.toggle('active', on);
  b.setAttribute('aria-pressed', String(on));
  b.title = on ? 'Incognito is on: nothing is recorded. Click to turn it off' : 'Incognito: stop recording what you play';
  if (typeof _drawHistory === 'function' && document.getElementById('history-list')?.innerHTML) _drawHistory();
}

async function toggleIncognito() {
  const on = !playerState?.incognito;
  await playerCommand('incognito', { on });
  if (playerState?.incognito === on) {
    toast(on ? 'Incognito: nothing you play is recorded until you turn it off' : 'Incognito off: listening is recorded again', 'success');
  }
}

async function playerCommand(cmd, body = {}) {
  if (!playerState?.renderer && cmd === 'play') {
    openRendererPicker();
    toast('Choose a device first');
    return;
  }
  try {
    const sent = WaxZone.get();
    const r = await fetch(`/api/player/${cmd}`, {
      method: 'POST',
      headers: waxHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(body),
    });
    const s = await r.json();
    if (s.error && !r.ok) toast(s.error, 'error');
    _applyState(s, sent);
  } catch (e) {
    toast('The player did not respond', 'error');
  }
  _schedulePoll(600);
}

function playAlbum(albumId, index = 0) {
  playerCommand('play', { album_id: albumId, index });
}

// ── repeat and shuffle (server/player.py set_repeat, set_shuffle): kept per device, with its queue ──

const REPEAT_NEXT = { off: 'all', all: 'one', one: 'off' };
const REPEAT_LABEL = { off: 'Repeat: off', all: 'Repeat: the whole queue', one: 'Repeat: this track' };

/** The repeat and shuffle buttons (the player bar's and the Now Playing screen's): lit when on. */
function showPlayModes(s) {
  const repeat = s?.repeat || 'off';
  const ours = !!(s && !s.external && s.queue_length);
  for (const b of document.querySelectorAll('[data-repeat]')) {
    b.setAttribute('aria-pressed', String(repeat !== 'off'));
    b.title = REPEAT_LABEL[repeat];
    b.setAttribute('aria-label', b.title);
    b.disabled = !ours;
    const icon = `bi ${repeat === 'one' ? 'bi-repeat-1' : 'bi-repeat'}${b.id === 'np-repeat' ? ' text-lg' : ''}`;
    if (b.firstElementChild?.className !== icon) b.innerHTML = `<i class="${icon}"></i>`;
  }
  for (const b of document.querySelectorAll('[data-shuffle]')) {
    b.setAttribute('aria-pressed', String(!!s?.shuffle));
    b.title = s?.shuffle ? 'Shuffle: on' : 'Shuffle';
    b.setAttribute('aria-label', b.title);
    b.disabled = !ours;
  }
}

function cycleRepeat() {
  const mode = REPEAT_NEXT[playerState?.repeat || 'off'];
  showPlayModes({ ...playerState, repeat: mode });  // at once; the device's answer confirms it
  playerCommand('repeat', { mode });
}

function toggleShuffle() {
  const on = !playerState?.shuffle;
  showPlayModes({ ...playerState, shuffle: on });
  playerCommand('shuffle', { on });
}

function togglePlay() {
  if (!playerState) return;
  if (playerState.track) _optimistic({ playing: !playerState.playing });  // the bar stops or goes on at once
  playerCommand(playerState.playing ? 'pause' : 'resume');
}

// ── seek bar: click or drag the thumb; the seek is sent once, on release ──

// ── smooth progress: the bar moves on its own between two updates (optimistic), redrawn on every device pixel,
// and each update from the device corrects it: a small difference is blended in without going backwards, a large one
// (a seek, another track) is taken as it is. Date.now(): the screenshot tests fix it, so nothing moves there.

let _anchor = null;  // { key, pos, at, dur, playing }: where the track was at time `at`
let _shownPos = 0;
let _shownPx = -1;
let _holdUntil = 0;  // just after a local seek: until the device reports the new place, the bar stays on the target
const SEEK_HOLD_MS = 6000;  // as server/player.py SEEK_HOLD: a device that never gets there has its own word after it

function _expected(now = Date.now()) {
  if (!_anchor) return 0;
  if (_anchor.here) {
    const p = BrowserPlayer.position();  // playing in this page: its own clock is exact
    if (p !== null) return p;
  }
  const p = _anchor.playing ? _anchor.pos + (now - _anchor.at) / 1000 : _anchor.pos;
  return _anchor.dur ? Math.min(p, _anchor.dur) : p;
}

function _anchorTo(s, dur) {
  const key = s.track ? `${s.track.id}:${s.index}` : s.now ? `now:${s.now.title}` : '';
  const now = Date.now();
  let pos = s.position || 0;
  const same = _anchor && _anchor.key === key;
  if (same && now < _holdUntil) {
    const expected = _expected(now);
    if (Math.abs(pos - expected) <= 3) _seekDone();  // the device is there
    else pos = expected;
  } else if (same && _anchor.playing && s.playing) {
    const expected = _expected(now);
    const diff = pos - expected;
    if (Math.abs(diff) < 2) pos = Math.max(_shownPos, expected + diff * 0.25);  // ease towards the device
  }
  _anchor = { key, pos, at: now, dur, playing: !!s.playing, here: !!s.track && s.renderer?.udn === BrowserPlayer.udn };
}

/** Optimistic change before the device confirms it: a seek, play or pause. */
function _optimistic(change) {
  if (!_anchor) return;
  const pos = 'pos' in change ? change.pos : _expected();
  _anchor = { ..._anchor, ...change, pos, at: Date.now() };
  if ('pos' in change) {
    _holdUntil = Date.now() + SEEK_HOLD_MS;
    for (const id of ['np-seek', 'npf-seek']) document.getElementById(id)?.classList.add('seeking');
  }
  _showPosition(pos, _anchor.dur);
}

function _seekDone() {
  _holdUntil = 0;
  for (const id of ['np-seek', 'npf-seek']) document.getElementById(id)?.classList.remove('seeking');
}

/** The time under the pointer, above a seek bar: on hover with a mouse, while dragging, while a finger is down. */
function attachSeekTip(seek, duration) {
  if (!seek || seek.querySelector('.seek-tip')) return;
  const tip = document.createElement('span');
  tip.className = 'seek-tip';
  tip.setAttribute('aria-hidden', 'true');
  seek.appendChild(tip);
  let down = false;
  const show = e => {
    const dur = duration();
    if (!dur || (e.pointerType === 'touch' && !down)) { tip.classList.remove('on'); return; }
    const r = seek.getBoundingClientRect();
    const f = Math.min(1, Math.max(0, (e.clientX - r.left) / r.width));
    tip.textContent = fmtDuration(f * dur);
    const half = tip.offsetWidth / 2;
    tip.style.left = `${Math.min(r.width - half, Math.max(half, f * r.width))}px`;  // kept inside the bar
    tip.classList.add('on');
  };
  seek.addEventListener('pointerdown', e => { down = true; show(e); });
  seek.addEventListener('pointermove', show);
  const hide = () => { down = false; if (!seek.classList.contains('dragging')) tip.classList.remove('on'); };
  seek.addEventListener('pointerup', () => { down = false; tip.classList.remove('on'); });
  seek.addEventListener('pointercancel', () => { down = false; tip.classList.remove('on'); });
  seek.addEventListener('pointerleave', hide);
}

function _tick() {
  requestAnimationFrame(_tick);
  if (_holdUntil && Date.now() >= _holdUntil) _seekDone();  // the device did not report the target: its word now
  if (!_anchor || !_anchor.playing || !_anchor.dur || _seeking) return;
  const pos = _expected();
  const seek = document.getElementById('np-seek');
  if (Math.round((pos / _anchor.dur) * seek.clientWidth * (window.devicePixelRatio || 1)) !== _shownPx) _showPosition(pos, _anchor.dur);
}
requestAnimationFrame(_tick);

function _showPosition(pos, dur) {
  _shownPos = pos;
  const seek = document.getElementById('np-seek');
  _shownPx = dur ? Math.round((pos / dur) * seek.clientWidth * (window.devicePixelRatio || 1)) : -1;
  const pct = dur ? `${Math.min(100, Math.max(0, (pos / dur) * 100))}%` : '0%';
  document.getElementById('np-progress').style.width = pct;
  document.getElementById('np-thumb').style.left = pct;
  seek.setAttribute('aria-valuemax', String(Math.round(dur)));
  seek.setAttribute('aria-valuenow', String(Math.round(pos)));
  seek.setAttribute('aria-valuetext', `${fmtDuration(pos)} of ${fmtDuration(dur)}`);
  document.getElementById('np-wave-pos').textContent = dur ? fmtDuration(pos) : '';
  document.getElementById('np-wave-dur').textContent = dur ? fmtDuration(dur) : '';
  const time = dur ? `${fmtDuration(pos)} / ${fmtDuration(dur)}` : '';
  const timeEl = document.getElementById('np-time');
  if (timeEl.textContent !== time) timeEl.textContent = time;
  if (typeof Waveform !== 'undefined') Waveform.setPosition(pos, dur);
}

function _seekCommand(position) {
  _optimistic({ pos: position });
  _seeking = true;
  playerCommand('seek', { position: Math.round(position) }).finally(() => { _seeking = false; });
}

function initSeekBar() {
  const seek = document.getElementById('np-seek');
  if (!seek) return;
  let drag = null;  // { pointerId, pos }
  const duration = () => playerState?.track?.duration || 0;
  attachSeekTip(seek, duration);
  const posAt = e => {
    const r = seek.getBoundingClientRect();
    return Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)) * duration();
  };
  const preview = pos => {
    drag.pos = pos;
    _showPosition(pos, duration());
    document.getElementById('np-time').textContent = `${fmtDuration(pos)} / ${fmtDuration(duration())}`;
  };
  const end = (e, commit) => {
    if (!drag || e.pointerId !== drag.pointerId) return;
    seek.classList.remove('dragging');
    const pos = drag.pos;
    drag = null;
    if (commit) _seekCommand(pos);
    else _seeking = false;
  };
  seek.addEventListener('pointerdown', e => {
    if (!duration() || e.button > 0) return;
    e.preventDefault();
    seek.setPointerCapture(e.pointerId);
    seek.classList.add('dragging');
    _seeking = true;  // polling must not move the thumb under the pointer
    drag = { pointerId: e.pointerId, pos: 0 };
    preview(posAt(e));
  });
  seek.addEventListener('pointermove', e => { if (drag && e.pointerId === drag.pointerId) preview(posAt(e)); });
  seek.addEventListener('pointerup', e => end(e, true));
  seek.addEventListener('pointercancel', e => end(e, false));
  seek.addEventListener('keydown', e => {
    const dur = duration();
    const step = { ArrowLeft: -10, ArrowRight: 10, PageDown: -60, PageUp: 60 }[e.key];
    if (!dur || !step || drag) return;
    e.preventDefault();
    const pos = Math.min(dur - 1, Math.max(0, (playerState.position || 0) + step));
    playerState.position = pos;
    _showPosition(pos, dur);
    _seekCommand(pos);
  });
}

let _volumeTimer = null;
let _volumeTouched = 0;  // last local change: polls in flight still carry the old level for a moment
let _volumeHeld = false;  // a finger on a volume slider: nothing moves it but the finger
const _maxVolume = () => playerState?.max_volume || 100;  // the device's limit, set in Settings

function setVolume(v) {
  v = Math.max(0, Math.min(_maxVolume(), Math.round(Number(v))));
  const vol = document.getElementById('np-volume');
  vol.value = v;
  vol.style.setProperty('--fill', `${v / _maxVolume() * 100}%`);
  _volumeTouched = Date.now();
  showVolumeOsd(v);
  if (typeof NowPlaying !== 'undefined') NowPlaying.showVolume(v);
  // sent while it moves, not only once it stops: at most every VOLUME_EVERY ms, the last value always
  clearTimeout(_volumeTimer);
  const wait = Math.max(0, VOLUME_EVERY - (performance.now() - _volumeSentAt));
  _volumeTimer = setTimeout(() => {
    _volumeSentAt = performance.now();
    playerCommand('volume', { volume: v });
  }, wait);
}

const VOLUME_EVERY = 150;  // ms between two volume commands while a finger, the wheel or the slider moves it
let _volumeSentAt = -VOLUME_EVERY;  // performance.now() of the last command sent

// big level in the middle of the screen while it changes; only reachable when the device has a volume
let _osdTimer = null;
function showVolumeOsd(v) {
  if (!playerState?.can_volume) return;
  const osd = document.getElementById('volume-osd');
  const icon = v === 0 ? 'bi-volume-mute-fill' : v < 50 ? 'bi-volume-down-fill' : 'bi-volume-up-fill';
  osd.querySelector('i').className = `bi ${icon} text-4xl text-primary`;
  const max = _maxVolume();
  document.getElementById('volume-osd-value').textContent = v;
  document.getElementById('volume-osd-fill').style.width = `${Math.min(100, v / max * 100)}%`;
  document.getElementById('volume-osd-limit').textContent = max < 100 ? `max ${max}` : '';
  osd.classList.add('show');
  clearTimeout(_osdTimer);
  _osdTimer = setTimeout(() => osd.classList.remove('show'), 1200);
}

// mouse wheel over the volume: up louder, down quieter (a wheel notch is 2 steps, trackpads add up).
// Also over the whole Now Playing screen (nowplaying.js).
/**
 * A volume slider for a finger (an iPad, a phone): a swipe along it, not a place on it. Right is louder, left quieter;
 * a slow drag fine-tunes (down to 0.4 of the slider's own scale), a fast swipe goes further (up to 2.5 times); a tap
 * nudges it TAP_STEPS towards its side of the handle (not a jump: a tap near the end must not blast the speakers); the
 * swipe goes on off the bar. The browser's own slider moved only from its small handle and a
 * slanted swipe scrolled the page. The mouse keeps the browser's slider. While held, no update from the device moves it.
 */
const TOUCH_VOLUME = { slow: 0.25, fast: 1.5, speed: 0.8, still: 6 };  // tuned on the iPad: 0.4 / 2.5 / 0.6 was too sensitive  // gain at a crawl, at a flick, the speed (px/ms) of 1x;
// how far (px) a finger may wander and still be a tap

/**
 * Volume with a finger (an iPad, a phone), on the whole volume area (`zone`: the slider, its icons, the level): a swipe
 * in any direction, right or up louder, left or down quieter, by its distance and speed (fine when slow, further when
 * fast), sent while it moves; a tap on the slider sets the volume there (its end is the device's limit, Settings), a
 * tap on a button is that button's. The mouse keeps the browser's slider.
 * While held, no update from the device moves it.
 */
function attachTouchVolume(input, zone = input) {
  if (!input || !zone || zone.dataset.touch) return;
  zone.dataset.touch = '1';
  let drag = null;  // { id, x, y, x0, y0, at, value, speed, moved, onSlider }
  // the browser's own slider (and the page's scroll) must not act on a finger too
  for (const type of ['touchstart', 'touchmove']) zone.addEventListener(type, e => e.preventDefault(), { passive: false });
  zone.addEventListener('pointerdown', e => {
    if (e.pointerType === 'mouse' || drag) return;
    if (!e.target.closest('button')) e.preventDefault();  // no jump to where the finger lands
    drag = { id: e.pointerId, x: e.clientX, y: e.clientY, x0: e.clientX, y0: e.clientY, at: performance.now(),
             value: Number(input.value), speed: 0, moved: false, onSlider: e.target === input };
    try { zone.setPointerCapture(e.pointerId); } catch (err) { /* a synthetic pointer: the moves still come */ }
    _volumeHeld = true;
  });
  zone.addEventListener('pointermove', e => {
    if (!drag || e.pointerId !== drag.id) return;
    e.preventDefault();
    if (!drag.moved && Math.hypot(e.clientX - drag.x0, e.clientY - drag.y0) < TOUCH_VOLUME.still) return;  // still a tap
    drag.moved = true;
    const dx = e.clientX - drag.x;
    const dy = e.clientY - drag.y;
    const now = performance.now();
    const dt = Math.max(1, now - drag.at);
    drag.speed = drag.speed * 0.6 + (Math.hypot(dx, dy) / dt) * 0.4;  // smoothed: one jerky event does not leap
    const gain = Math.min(TOUCH_VOLUME.fast, Math.max(TOUCH_VOLUME.slow, drag.speed / TOUCH_VOLUME.speed));
    const span = Number(input.max || 100) - Number(input.min || 0);
    const width = input.getBoundingClientRect().width || 200;
    const along = dx - dy;  // right and up: louder (the screen's y grows downwards)
    drag.value = Math.min(Number(input.max || 100), Math.max(Number(input.min || 0), drag.value + along * (span / width) * gain));
    drag.x = e.clientX;
    drag.y = e.clientY;
    drag.at = now;
    if (Math.round(drag.value) !== Number(input.value)) setVolume(Math.round(drag.value));
  });
  const end = e => {
    if (!drag || e.pointerId !== drag.id) return;
    if (!drag.moved && e.type === 'pointerup' && drag.onSlider) {  // a tap on the slider: the volume where it was tapped
      const r = input.getBoundingClientRect();
      const min = Number(input.min || 0);
      const f = Math.min(1, Math.max(0, (drag.x0 - r.left) / (r.width || 1)));
      setVolume(Math.round(min + f * (Number(input.max || 100) - min)));
    }
    drag = null;
    _volumeHeld = false;
    _volumeTouched = Date.now();  // the device's next readings may still carry the level from before
  };
  zone.addEventListener('pointerup', end);
  zone.addEventListener('pointercancel', end);
}

function initVolumeWheel(el = document.getElementById('np-volume-wrap')) {
  let acc = 0;
  el.addEventListener('wheel', e => {
    if (!playerState?.can_volume) return;
    const box = e.target.closest?.('[data-wheel-scrolls]');  // a box with more to read (the album's details): the wheel scrolls it
    if (box && box.scrollHeight > box.clientHeight + 1) return;
    e.preventDefault();
    const px = e.deltaMode === 1 ? e.deltaY * 33 : e.deltaMode === 2 ? e.deltaY * 400 : e.deltaY;
    acc -= px;
    const steps = Math.trunc(acc / 50);
    if (!steps) return;
    acc -= steps * 50;
    setVolume(Number(document.getElementById('np-volume').value) + steps);
  }, { passive: false });
}

// ── now-playing bar ──────────────────────────────────────

/** This page now plays on another device (chosen here, or the server answered about another one): its own queue. */
function _zoneChanged(zone) {
  WaxZone.set(zone);
  _anchor = null;
  _queueVersion = -1;
  if (queueIsOpen() && drawerTab === 'queue') setTimeout(() => _loadQueue(true), 0);
}

/** `sent`: the device the request was about. An answer about a device this page has left since is dropped. */
function _applyState(s, sent) {
  if (!s || s.renderer === undefined) return;
  if (sent !== undefined && sent !== WaxZone.get()) return;
  if (s.zone !== undefined && s.zone !== WaxZone.get()) _zoneChanged(s.zone);
  const heard = s.track && !s.external && s.renderer?.udn === BrowserPlayer.udn ? BrowserPlayer.position() : null;
  if (heard !== null) s.position = heard;  // playing here: the page knows the position better than its last sync
  playerState = s;
  BrowserPlayer.onState(s);
  _rendererLabel();
  _applyIncognito(!!s.incognito);
  const bar = document.getElementById('now-playing');
  const t = s.track;
  const visible = !!(s.renderer && (t || s.external || s.queue_length));
  bar.classList.toggle('hidden', !visible);
  document.body.classList.toggle('has-now-playing', visible);
  if (typeof Waveform !== 'undefined') Waveform.update(visible ? s : null);
  if (typeof NowPlaying !== 'undefined') NowPlaying.update(s);
  if (!visible) return;

  const art = document.getElementById('np-art');
  const now = !t && s.external ? s.now : null;  // the device's own playback (radio, Spotify...), when it tells
  const src = t && t.art_hash ? `/art/${t.art_hash}-300.jpg` : now?.art ? `/api/player/art?v=${encodeURIComponent(now.art)}&zone=${encodeURIComponent(s.zone || '')}` : '';
  if (art.dataset.src !== src) {
    art.dataset.src = src;
    art.innerHTML = src ? `<img src="${esc(src)}" class="w-full h-full object-cover">` : '<i class="bi bi-vinyl text-xl text-outline-v"></i>';
  }
  const idleQueue = !t && !s.external;
  document.getElementById('np-title').textContent = t ? t.title
    : now ? (now.title || now.source || 'Playing from another source')
    : (idleQueue ? `${s.queue_length} tracks queued` : 'Playing from another source');
  document.getElementById('np-artist').textContent = t ? `${t.artist} · ${t.album}`
    : now ? [now.artist, now.source || s.renderer.name].filter(Boolean).join(' · ')
    : (idleQueue ? 'Press play to start' : s.renderer.name);
  document.getElementById('np-art').onclick = t || s.external ? openNowPlaying : null;  // the cover opens the full player
  const heart = document.getElementById('np-heart');
  const heartKey = t ? `${t.id}:${t.liked}` : '';
  if (heart.dataset.key !== heartKey) {  // redraw only on change, so a click is never swallowed
    heart.dataset.key = heartKey;
    heart.innerHTML = t ? heartButton('track', t.id, t.liked, 'text-lg') : '';
  }

  const dur = t?.duration || now?.duration || 0;  // another source: progress shown, seeking stays with our tracks
  document.getElementById('np-seek').classList.toggle('no-track', !t?.duration);
  document.getElementById('np-seek').classList.toggle('no-length', !dur);  // live radio: nothing to show
  _anchorTo(s, dur);
  if (!_seeking) _showPosition(_expected(), dur);
  document.getElementById('np-play').innerHTML = `<i class="bi ${s.playing ? 'bi-pause-fill' : 'bi-play-fill'} text-2xl"></i>`;
  showPlayModes(s);
  document.getElementById('np-prev').disabled = !t && !s.has_previous;
  document.getElementById('np-next').disabled = !s.has_next;

  const vol = document.getElementById('np-volume');
  const volWrap = document.getElementById('np-volume-wrap');
  // keep 'hidden' (phones) and only allow the desktop layout when the device has a volume
  volWrap.classList.toggle('md:flex', !!s.can_volume && s.volume !== null);
  const max = s.max_volume || 100;
  if (vol.max !== String(max)) vol.max = max;  // the slider ends at the device's limit
  if (s.volume !== null && !_volumeHeld && document.activeElement !== vol && Date.now() - _volumeTouched > 2000) vol.value = s.volume;  // above the limit: pinned at the end
  vol.style.setProperty('--fill', `${vol.value / max * 100}%`);
  document.getElementById('np-volume-wrap').title = max < 100 ? `Volume, up to ${max} (scroll to change)` : 'Volume (scroll to change)';

  _markCurrentTrack();
  // keep an open Up next panel in sync (track changes, edits from another phone)
  if (queueIsOpen() && drawerTab === 'queue' && s.queue_version !== _queueVersion) _loadQueue();
  if (queueIsOpen() && drawerTab === 'album') loadDrawerAlbum();
  if (typeof historyOnPlayerState === 'function') historyOnPlayerState(s);
}

/** Highlight the playing track in an open album page. */
function _markCurrentTrack() {
  const id = playerState?.track?.id;
  document.querySelectorAll('.track-row[data-track-id]').forEach(row => {
    row.classList.toggle('track-current', Number(row.dataset.trackId) === id);
  });
}

// ── the server's clock: the VU meters place the precise position (state.clock) on this page's time ──
// Each poll gives the server's time; the one with the shortest round trip of the last 20 is the most accurate.
const _offsetSamples = [];
let serverOffset = null;  // server clock minus this page's, in ms (null until a poll has told)

function _noteServerTime(s, sentAt, receivedAt) {
  if (!s?.server_time) return;
  _offsetSamples.push({ rtt: receivedAt - sentAt, off: s.server_time * 1000 - (sentAt + receivedAt) / 2 });
  if (_offsetSamples.length > 20) _offsetSamples.shift();
  serverOffset = _offsetSamples.reduce((a, b) => (b.rtt < a.rtt ? b : a)).off;
}

async function pollPlayer() {
  try {
    const sent = WaxZone.get();
    const sentAt = Date.now();
    const s = await apiGet('/api/player');
    _noteServerTime(s, sentAt, Date.now());
    _applyState(s, sent);
  } catch (e) { /* offline: keep the last state */ }
  // a background tab only needs to notice a track change now and then
  _schedulePoll(document.hidden ? 15000 : playerState?.playing ? 1000 : 4000);
}

document.addEventListener('visibilitychange', () => { if (!document.hidden) _schedulePoll(0); });

function _schedulePoll(ms) {
  clearTimeout(_playerPoll);
  _playerPoll = setTimeout(pollPlayer, ms);
}

// ── queue ────────────────────────────────────────────────

let _queueVersion = -1;

async function _queueCommand(op, body = {}) {
  const sent = WaxZone.get();
  const r = await fetch(`/api/player/queue/${op}`, {
    method: 'POST',
    headers: waxHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify(body),
  });
  const s = await r.json();
  if (!r.ok) {
    toast(s.error || 'The queue could not be changed', 'error');
    return null;
  }
  _applyState(s, sent);
  return s;
}

async function _queueAdd(body, where) {
  const s = await _queueCommand('add', { ...body, where });
  if (!s) return;
  const idle = !s.playing && !s.external;
  if (where === 'next') toast(idle ? 'Added to the queue: press play' : 'Plays next', 'success');
  else toast(idle ? 'Added to the queue: press play' : 'Added to the queue', 'success');
  if (queueIsOpen()) _loadQueue(true);
}

function queueAlbum(albumId, where) { _queueAdd({ album_id: albumId }, where); }
function queueTracks(trackIds, where) { _queueAdd({ track_ids: trackIds }, where); }

function _queueRowHtml(it, total, current = -1) {
  const art = it.art_hash ? `<img src="/art/${esc(it.art_hash)}-300.jpg" class="w-10 h-10 rounded object-cover">` : '<div class="w-10 h-10 rounded bg-surface-low flex items-center justify-center"><i class="bi bi-vinyl text-outline-v"></i></div>';
  const cls = it.current ? 'current' : (it.played ? 'played' : '');
  const buttons = it.current ? '<i class="bi bi-volume-up-fill text-primary px-2"></i>' : `
      <button class="track-action" onclick="event.stopPropagation();queueMove(${it.pos}, ${it.pos - 1})" ${it.pos === 0 || it.pos === current + 1 ? 'disabled' : ''} title="Move up"><i class="bi bi-chevron-up"></i></button>
      <button class="track-action" onclick="event.stopPropagation();queueMove(${it.pos}, ${it.pos + 1})" ${it.pos === total - 1 ? 'disabled' : ''} title="Move down"><i class="bi bi-chevron-down"></i></button>
      <button class="track-action" onclick="event.stopPropagation();queueRemove(${it.pos})" title="Remove"><i class="bi bi-x-lg"></i></button>`;
  return `
    <div class="queue-row ${cls}" onclick="queueJump(${it.pos})" title="Play this track">
      ${art}
      <div class="min-w-0">
        <p class="queue-title text-sm text-on-surface truncate">${esc(it.title)}</p>
        <p class="text-xs text-on-surface-v truncate">${esc(it.artist)} · ${esc(it.album)} · ${fmtDuration(it.duration)}</p>
      </div>
      <div class="flex items-center">${buttons}</div>
    </div>`;
}

async function _loadQueue(force = false) {
  const q = await apiGet('/api/player/queue');
  if (!force && q.version === _queueVersion) return;
  _queueVersion = q.version;
  const list = document.getElementById('queue-list');
  if (!q.items.length) {
    list.innerHTML = '<div class="text-center py-10 text-outline"><i class="bi bi-music-note-list text-4xl text-outline-v block mb-3"></i>The queue is empty. Use “Play next” or “Add to queue” on an album or a track.</div>';
    document.getElementById('queue-clear').disabled = true;
    return;
  }
  // the future only: what was played is in the History tab
  const items = q.items.filter(it => q.index < 0 || it.pos >= q.index);
  const upcoming = items.filter(it => it.pos > q.index).length;
  const total = q.items.length;
  document.getElementById('queue-clear').disabled = upcoming === 0;
  let html = '';
  let last = null;
  items.forEach(it => {
    if (it.pos === q.index) html += '<div class="queue-section">Now playing</div>';
    if (it.pos === q.index + 1) html += `<div class="queue-section">Up next · ${upcoming}</div>`;
    if (q.index < 0 && it.pos === 0) html += `<div class="queue-section">Queued · ${items.length}</div>`;
    if (it.disc_name && (it.album_id !== last?.album_id || it.disc_no !== last?.disc_no)) {  // a set or a box set: which disc plays next
      html += `<div class="queue-disc">Disc ${it.disc_no}${_discTitle(it.disc_name, it.album) ? ` · ${esc(it.disc_name)}` : ''}</div>`;
    }
    last = it;
    html += _queueRowHtml(it, total, q.index);  // nothing moves above the current track: that is the past
  });
  list.innerHTML = html;
  list.querySelector('.queue-row.current')?.scrollIntoView({ block: 'nearest' });
}

const _QUEUE_PINNED = 'wax.queueOpen';  // wide screens remember an open drawer across reloads

function queueIsOpen() {
  return document.body.classList.contains('queue-open');
}

function _setQueueOpen(open) {
  document.body.classList.toggle('queue-open', open);
  document.getElementById('queue-drawer').setAttribute('aria-hidden', String(!open));
  const btn = document.getElementById('np-queue');
  btn.classList.toggle('active', open);
  btn.setAttribute('aria-expanded', String(open));
  if (window.matchMedia('(min-width: 1024px)').matches) localStorage.setItem(_QUEUE_PINNED, open ? '1' : '');
}

function openQueue() {
  _setQueueOpen(true);
  if (typeof loadDrawerTab === 'function') loadDrawerTab();  // at load (a pinned drawer) history.js fills it
}

function closeQueue() {
  _setQueueOpen(false);
}

function toggleQueue() {
  if (queueIsOpen()) closeQueue();
  else openQueue();
}

document.addEventListener('keydown', e => {
  // Escape closes a dialog first (album, device picker), then the drawer
  if (e.key === 'Escape' && queueIsOpen() && !AppModal.top()) closeQueue();
});

if (localStorage.getItem(_QUEUE_PINNED) && window.matchMedia('(min-width: 1024px)').matches) openQueue();

async function queueJump(pos) {
  if (await _queueCommand('jump', { pos })) _loadQueue(true);
}
async function queueMove(pos, to) {
  if (await _queueCommand('move', { pos, to })) _loadQueue(true);
}
async function queueRemove(pos) {
  if (await _queueCommand('remove', { pos })) _loadQueue(true);
}
async function clearUpcoming() {
  if (await _queueCommand('clear')) {
    toast('Cleared what comes next');
    _loadQueue(true);
  }
}
