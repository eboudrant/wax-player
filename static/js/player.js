// ─────────────────────────────────────────────────────────────────
//  PLAYER: renderer picker, play commands, now-playing bar
//  The server owns the queue and talks to the renderer; the browser only sends commands and polls state.
// ─────────────────────────────────────────────────────────────────

let playerState = null;
let _playerPoll = null;
let _rendererPoll = null;
let _renderersSeen = [];  // the devices of the list, as last drawn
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
  if (icon) icon.className = `bi ${DeviceKinds.icon(DeviceKinds.of(r), true)}`;
  const connected = !!r && !!playerState.connected;
  btn.classList.toggle('connected', connected);
  btn.classList.toggle('offline', !!r && !connected);
  btn.title = !r ? 'Choose the device to play on'
    : here ? 'Playing in this browser. Choose the device to play on'
    : connected ? `Connected to ${r.name}. Choose the device to play on`
    : playerState.standby ? `${r.name} is in standby. Choose the device to play on`
    : DeviceKinds.gone(r, playerState) ? `${r.name} is out of reach. Choose the device to play on`
    : `${r.name} is not answering. Choose the device to play on`;
}

/** A device of the list. The chosen one's name is bold and its icon filled; the power button (sleep.js) shows whether it is asleep, a screen reader hears both.
 *  `udn`: an id the device gives itself. Read from data-udn, never written inside the script: a quote in it would be code. `subHtml`: what the device is.
 *  `gone`: out of reach: faint, it says so, and it cannot be chosen until it answers. */
function _rendererRowHtml({ selected, onclick = 'selectRenderer(this.dataset.udn)', icon, name, subHtml, udn = '', gone = false, asleep = false }) {
  return `
    <button class="flex-1 min-w-0 w-full flex items-center gap-3 px-3 py-3 rounded-lg text-left transition-colors hover:bg-surface-high/60"
            data-udn="${esc(udn)}" data-on-click="${onclick}" ${selected ? 'aria-current="true"' : ''} ${Locked.html(gone && 'This device does not answer. Check that it is on, and on the same network.')}>
      <i class="bi ${icon} ${selected && !gone ? 'text-primary' : 'text-outline'} ${gone ? 'opacity-[0.45]' : ''} text-xl"></i>
      <span class="flex-1 min-w-0">
        <span class="play-on-name block text-sm truncate ${gone ? 'opacity-70' : ''}">${esc(name)}</span>${asleep ? '<span class="sr-only">Asleep</span>' : ''}
        <span class="block text-xs text-outline truncate">${gone ? 'Out of reach' : subHtml}</span>
      </span>
    </button>`;
}

function _rendererListHtml(s) {
  // this browser first: always there, it needs no network device (server/browser.py)
  const mine = BrowserPlayer.udn;
  const kind = DeviceKinds.named(BrowserPlayer.name);
  const here = _rendererRowHtml({ selected: s.selected === mine, onclick: 'selectThisBrowser()', icon: DeviceKinds.icon(kind, s.selected === mine), name: 'This browser',
    subHtml: esc(BrowserPlayer.name) });
  const devices = s.renderers.filter(r => r.udn !== mine);
  if (!devices.length) {
    return `${here}<div class="text-center py-6 text-outline">
      <i class="bi bi-speaker text-4xl text-outline-v block mb-3"></i>
      <p>${s.searching ? 'Looking for devices on your network…' : 'No network device found.'}</p>
      ${s.filter ? `<p class="text-xs mt-2">Showing devices matching “${esc(s.filter)}”.</p>` : ''}
    </div>`;
  }
  return here + devices.map(r => (r.browser
    ? _rendererRowHtml({ selected: r.selected, icon: DeviceKinds.icon(DeviceKinds.of(r), r.selected), name: r.name, subHtml: esc(DeviceKinds.says(r)), udn: r.udn, gone: DeviceKinds.gone(r, playerState) })
    : `
    <div class="flex items-center gap-2">${_rendererRowHtml({ selected: r.selected, icon: DeviceKinds.icon('', r.selected), name: r.name, udn: r.udn, asleep: r.power === 'standby',
    subHtml: r.rooms?.length ? esc(r.rooms.join(', ')) : `${esc(r.manufacturer)} ${esc(r.model)}${DeviceTest.markHtml(r)}` })}${Sleep.button(r)}
    </div>`)).join('') + DeviceTest.askHtml(devices);
}

let _choices = 0;  // taps in the list: an answer that comes after a later tap is not taken
let _listOpened = 0;  // times it was opened: an answer closes only the list it was tapped in
const SELECT_PATIENCE = 30000;  // ms: the music may move with it, to a device that takes its time to wake

async function selectThisBrowser() {
  const was = playerState, opened = _listOpened;
  const tap = Asleep.forList.tapped();
  if (tap === false) return;
  _choices += 1;
  if (!await BrowserPlayer.select()) Asleep.forList.refused(tap);
  else {
    const again = Asleep.forList.chosen(tap);
    if (opened === _listOpened) AppModal.hide('renderer-modal');
    if (again) return again();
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
  const list = document.getElementById('renderer-list');
  const again = ms => {
    clearTimeout(_rendererPoll);
    if (AppModal.getInstance('renderer-modal')) _rendererPoll = setTimeout(_refreshRendererList, ms);
  };
  try {
    const s = await apiGet('/api/renderers');
    _renderersSeen = s.renderers;
    Asleep.listed(s.renderers);
    const html = _rendererListHtml(s);
    // only redraw on change: a redraw under the pointer would swallow the click
    if (list.dataset.html !== html) {
      list.dataset.html = html;
      list.innerHTML = html;
    }
    const btn = document.getElementById('renderer-search');
    btn.disabled = s.searching;
    if (btn.dataset.searching !== String(s.searching)) {  // the same for this button
      btn.dataset.searching = s.searching;
      btn.innerHTML = s.searching
        ? '<span class="inline-block w-3 h-3 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></span> Searching…'
        : '<i class="bi bi-arrow-repeat"></i> Search again';
    }
    again(s.searching ? 1000 : 4000);
  } catch (e) {
    list.dataset.html = '';  // the next answer is drawn, also when it is the one from before
    list.innerHTML = '<p class="text-danger text-sm py-4">Could not load devices.</p>';
    again(4000);
  }
}

/** `again`: the start of music that opens the list, played on the device chosen there. */
function openRendererPicker(again = null) {
  if (OUTSIDE) return;  // this browser is the only device
  _listOpened += 1;
  Asleep.forList.opened(again);
  AppModal.show('renderer-modal');
  document.getElementById('renderer-modal').addEventListener('modal:hide', Asleep.forList.closed, { once: true });
  Sleep.picker();
  _refreshRendererList();
}

async function searchRenderers() {
  try {
    await apiPost('/api/renderers/search');
  } catch (e) {
    toast(failureText(e), 'error');
    return;
  }
  _refreshRendererList();
}

async function selectRenderer(udn) {
  const tap = Asleep.forList.tapped();
  if (tap === false) return;
  if ((!tap || playerState?.renderer) && await Asleep.choosing(udn, () => selectRenderer(udn))) return Asleep.forList.refused(tap);
  const mine = ++_choices, opened = _listOpened;
  try {
    const s = await apiPost('/api/renderers/select', { udn }, SELECT_PATIENCE);
    if (mine !== _choices || Asleep.forList.replaced(tap)) return;
    const was = playerState;
    _applyState(s);
    const again = Asleep.forList.chosen(tap);
    if (opened === _listOpened) AppModal.hide('renderer-modal');
    if (again) {
      Asleep.meant();
      return again();
    }
    toast(playerState.playing ? `Now playing on ${playerState.renderer.name}` : `${playerState.renderer.name} selected`, 'success');
    _toastLeftBehind(was);
  } catch (e) {
    if (mine !== _choices || Asleep.forList.replaced(tap)) return;
    Asleep.forList.refused(tap);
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
    toast(on ? 'Incognito: nothing you put in the queue is recorded until you turn it off' : 'Incognito off: listening is recorded again', 'success');
  }
}

const PLAYS = new Set(['play', 'resume', 'next', 'previous', 'queue/jump']);  // what starts music

/** What a "play" is about, as the page knows it; '' when it is several albums, or not known. */
function _musicName({ album_id, track_id, index, playlist, track_ids, episode }) {
  if (episode !== undefined) return Podcasts.nameOf(episode);
  if (playlist !== undefined) return Playlists.nameOf(playlist);
  const seen = [...(_currentAlbum?.tracks || []), ..._searchResults];
  if (track_id !== undefined) return seen.find(t => t.id === track_id)?.title || '';
  if (track_ids) return track_ids.length === 1 ? seen.find(t => t.id === track_ids[0])?.title || '' : '';
  if (index && _currentAlbum?.id === album_id) return _currentAlbum.tracks[index]?.title || '';
  return (_currentAlbum?.id === album_id ? _currentAlbum : albums.find(a => a.id === album_id))?.title || '';
}

/** `patience`: ms after which no answer is a failure, for a command that others wait for. */
function playPrevious() { playerCommand('previous'); }
function playNext() { playerCommand('next'); }
function playTracks(ids) { playerCommand('play', { track_ids: ids }); }
/** The album, from this track on. */
function playFromTrack(album, track) { playerCommand('play', { album_id: album, track_id: track }); }

async function playerCommand(cmd, body = {}, patience = 0) {
  if (PLAYS.has(cmd) && !playerState?.renderer && !await Asleep.hasDevice({ start: cmd, body, again: () => playerCommand(cmd, body, patience) })) return;
  if (cmd === 'pause' || cmd === 'stop') Asleep.halted();
  if (PLAYS.has(cmd) && Asleep.far() && await Asleep.asks({ start: cmd, body, name: _musicName(body), again: () => playerCommand(cmd, body, patience) })) return;
  if (playerState?.renderer?.udn === BrowserPlayer.udn && BrowserPlayer.press(cmd)) return _pressedHere();
  if (PLAYS.has(cmd) && !await BrowserPlayer.comeHere()) return;
  try {
    WaxZone.used();
    const sent = WaxZone.get();
    const r = await fetch(`/api/player/${cmd}`, {
      signal: patience ? AbortSignal.timeout?.(patience) : undefined,
      method: 'POST',
      headers: waxHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(body),
    });
    const s = await r.json();
    if (s.error && !r.ok) {
      toast(s.error, 'error');
      _toldError = s.error;
    }
    _applyState(s, sent);
    if (cmd === 'play' && r.ok && sent === WaxZone.get()) Playlists.started?.(body, s);
  } catch (e) {
    toast(failureText(e), 'error');
  }
  _schedulePoll(600);
}

/** The music of this page was paused or goes on, at once: shown so, then told to the server. Without an answer it is told when it is there again. */
async function _pressedHere() {
  const sent = WaxZone.get();
  if (playerState.zone === undefined || playerState.zone === sent) {
    const at = _levelAt;
    _applyState({ ...playerState });
    _levelAt = at;  // nothing new was heard of the level
  }
  const s = await BrowserPlayer.tell();
  if (s) _applyState(s, sent);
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
  const ours = !!(s && !s.external && s.queue_length) && !Jam.runsHere();
  const why = Jam.runsHere() ? 'Everybody takes turns in a jam.' : s?.external ? 'Something else plays on this device, not your queue.' : '';
  for (const b of document.querySelectorAll('[data-repeat]')) {
    b.setAttribute('aria-pressed', String(repeat !== 'off'));
    b.title = REPEAT_LABEL[repeat];
    b.setAttribute('aria-label', b.title);
    b.disabled = !ours && !why;
    Locked.set(b, why);
    const icon = `bi ${repeat === 'one' ? 'bi-repeat-1' : 'bi-repeat'}${b.id === 'np-repeat' ? ' text-lg' : ''}`;
    if (b.firstElementChild?.className !== icon) b.innerHTML = `<i class="${icon}"></i>`;
  }
  for (const b of document.querySelectorAll('[data-shuffle]')) {
    b.setAttribute('aria-pressed', String(!!s?.shuffle));
    b.title = s?.shuffle ? 'Shuffle: on' : 'Shuffle';
    b.setAttribute('aria-label', b.title);
    b.disabled = !ours && !why;
    Locked.set(b, why);
  }
}

const _modesWished = {};  // repeat and shuffle on their way to the server: { value, zone }

/** Shown at once, and what the next tap goes on from: a state that comes before the answer to `send` is from before. */
async function _wishMode(name, value, send) {
  const wish = _modesWished[name] = { value, zone: WaxZone.get() };
  if (playerState) playerState[name] = value;
  showPlayModes(playerState);
  try {
    await send();
  } finally {
    if (_modesWished[name] === wish) delete _modesWished[name];
  }
}

function cycleRepeat() {
  const mode = REPEAT_NEXT[playerState?.repeat || 'off'];
  _wishMode('repeat', mode, () => playerCommand('repeat', { mode }, QUEUE_PATIENCE));
}

function toggleShuffle() {
  const on = !playerState?.shuffle;
  _wishMode('shuffle', on, () => _inQueueTurn(async () => {
    await playerCommand('shuffle', { on }, QUEUE_PATIENCE);
    _queueVersion = -1;  // dealt anew
  }));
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

let _anchor = null;  // { key, pos, at, dur, playing, floor }: where the track was at time `at`; what is shown waits at `floor`
let _shownPos = 0;
let _shownPx = -1;
let _holdUntil = 0;  // just after a local seek: until the device reports the new place, the bar stays on the target
const SEEK_HOLD_MS = 6000;  // as server/player.py SEEK_HOLD: a device that never gets there has its own word after it

/** The place to show: when the clock was corrected backwards, it stands still for a moment until the clock is there. */
function _expected(now = Date.now()) {
  return Math.max(_clockPos(now), _anchor?.floor || 0);
}

function _clockPos(now) {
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
  let floor = 0;
  const same = _anchor && _anchor.key === key;
  if (same && now < _holdUntil) {
    const expected = _clockPos(now), own = s.renderer?.udn === BrowserPlayer.udn ? BrowserPlayer.position() : null;  // the server knows the new place before this page's own player is there
    if (Math.abs((own ?? pos) - expected) <= 3 && !Jumps.waits()) _seekDone();  // the device is there
    else pos = expected;
  } else if (same && _anchor.playing && s.playing) {
    const expected = _clockPos(now);
    const diff = pos - expected;
    if (Math.abs(diff) < 2) {  // ease towards the device, never backwards
      pos = expected + diff * 0.25;
      if (_shownPos - pos < 2) floor = _shownPos;  // more than that: it plays in this page and began again, whose clock knew it first
    }
  }
  _anchor = { key, pos, floor, at: now, dur, playing: !!s.playing, here: !!s.track && s.renderer?.udn === BrowserPlayer.udn && !_holdUntil };
}

/** Optimistic change before the device confirms it: a seek, play or pause. */
function _optimistic(change) {
  if (!_anchor) return;
  const pos = 'pos' in change ? change.pos : _expected();
  _anchor = { ..._anchor, ...change, pos, floor: 0, at: Date.now() };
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
  if (playedEdge(pos, _anchor.dur, seek.clientWidth) !== _shownPx) _showPosition(pos, _anchor.dur);
}
requestAnimationFrame(_tick);

function _showPosition(pos, dur) {
  _shownPos = pos;
  const seek = document.getElementById('np-seek');
  _shownPx = playedEdge(pos, dur, seek.clientWidth);
  const pct = dur ? `${Math.min(100, Math.max(0, (pos / dur) * 100))}%` : '0%';
  document.getElementById('np-progress').style.width = pct;
  document.getElementById('np-thumb').style.left = pct;
  // many times a second: only what changed is written
  const attr = (name, value) => { if (seek.getAttribute(name) !== value) seek.setAttribute(name, value); };
  const text = (id, value) => { const e = document.getElementById(id); if (e.textContent !== value) e.textContent = value; };
  attr('aria-valuemax', String(Math.round(dur)));
  attr('aria-valuenow', String(Math.round(pos)));
  attr('aria-valuetext', `${fmtDuration(pos)} of ${fmtDuration(dur)}`);
  text('np-wave-pos', dur ? fmtDuration(pos) : '');
  text('np-wave-dur', dur ? fmtDuration(dur) : '');
  const time = dur ? `${fmtDuration(pos)} / ${fmtDuration(dur)}` : '';
  const timeEl = document.getElementById('np-time');
  if (timeEl.textContent !== time) timeEl.textContent = time;
  if (typeof Waveform !== 'undefined') Waveform.setPosition(pos, dur);
}

function _seekCommand(position) {
  Jumps.drop();
  _optimistic({ pos: position });
  _seeking = true;
  playerCommand('seek', { position: Math.round(position) })
    .finally(() => { _seeking = document.getElementById('np-seek').classList.contains('dragging'); });  // a finger may hold it again
}

function initSeekBar() {
  const seek = document.getElementById('np-seek');
  if (!seek) return;
  let drag = null;  // { pointerId, pos, track }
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
    const { pos, track } = drag;
    drag = null;
    if (commit && playerState?.track?.id === track) _seekCommand(pos);  // not in the next one, which began meanwhile
    else _seeking = false;
  };
  seek.addEventListener('pointerdown', e => {
    if (!duration() || e.button > 0) return;
    e.preventDefault();
    seek.setPointerCapture(e.pointerId);
    seek.classList.add('dragging');
    _seeking = true;  // polling must not move the thumb under the pointer
    Jumps.drop();
    drag = { pointerId: e.pointerId, pos: 0, track: playerState.track.id };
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
let _volumeHeld = false;  // a finger or the mouse button on a volume slider: nothing else moves it
let _volumeWanted = 0;  // the last level this page asked for
let _levelAt = 0;  // when the server last said the level of this page's device
const LEVEL_FRESH = 6000;  // ms: older than this, somebody may have turned it down since (the page was hidden, the server away)
const _maxVolume = () => playerState?.max_volume || 100;  // the device's limit, set in Settings

/** The level a step, a notch or a swipe counts from: what this page asked for a moment ago, else what the device said a moment ago; never where a
 *  slider was left, which may be far louder. null: not known now. It is asked for, and nothing is sent. */
function _levelNow() {
  if (_deviceUnseen()) return _askLevel();
  if (Date.now() - _volumeTouched <= 2000) return _volumeWanted;
  const level = playerState?.volume;
  if (typeof level === 'number' && Date.now() - _levelAt < LEVEL_FRESH) return Math.min(level, _maxVolume());
  return _askLevel();
}

/** Another tab of this browser chose another device, and this page has not heard of that one yet: what it shows is about the one before. */
const _deviceUnseen = () => playerState?.zone !== undefined && playerState.zone !== WaxZone.get();

function _askLevel() {
  if (!_polling) _schedulePoll(0);  // one answer is waited for at a time
  return null;
}

function volumeStep(delta) {
  if (!playerState?.can_volume) return;
  const level = _levelNow();
  if (level !== null) setVolume(level + delta);
}

function setVolume(v) {
  if (_deviceUnseen()) return void _askLevel();
  v = Math.max(0, Math.min(_maxVolume(), Math.round(Number(v))));
  const vol = document.getElementById('np-volume');
  vol.value = v;
  vol.style.setProperty('--fill', `${v / _maxVolume() * 100}%`);
  _volumeTouched = Date.now();
  _volumeWanted = v;
  showVolumeOsd(v);
  if (typeof NowPlaying !== 'undefined') NowPlaying.showVolume(v);
  // sent while it moves, not only once it stops: at most every VOLUME_EVERY ms, the last value always
  clearTimeout(_volumeTimer);
  const zone = WaxZone.get();
  const wait = Math.max(0, VOLUME_EVERY - (performance.now() - _volumeSentAt));
  _volumeTimer = setTimeout(() => {
    if (WaxZone.get() !== zone) return;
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

/** The mouse button is down on a volume slider. */
function _holdVolume() {
  _volumeHeld = true;
  const over = new AbortController();
  const end = () => {
    over.abort();
    _volumeHeld = false;
  };
  for (const type of ['pointerup', 'pointercancel', 'blur', 'contextmenu']) window.addEventListener(type, end, { signal: over.signal });  // let go anywhere
  window.addEventListener('pointermove', e => { if (!e.buttons) end(); }, { signal: over.signal });  // or where the page did not hear of it
}

/**
 * Volume with a finger (an iPad, a phone), on the whole volume area (`zone`: the slider, its icons, the level): a swipe
 * in any direction, right or up louder, left or down quieter, by its distance and speed, and a quick flick up or down
 * 5 (volume-swipe.js), sent while it moves; a tap on the slider sets the volume there (its end is the device's limit, Settings), a
 * tap on a button is that button's. The mouse keeps the browser's slider.
 * While held, no update from the device moves it, for the mouse too. Let go, it follows the device, also with the focus still on it.
 */
function attachTouchVolume(input, zone = input) {
  if (!input || !zone || zone.dataset.touch) return;
  zone.dataset.touch = '1';
  let drag = null;  // { id, onSlider, button, touch, way: where the finger is (VolumeSwipe) }
  // the browser's own slider (and the page's scroll) must not act on a finger too
  for (const type of ['touchstart', 'touchmove']) zone.addEventListener(type, e => {
    e.preventDefault();
    if (drag) drag.touch = true;  // no click comes after this: a tap on a button is clicked below
  }, { passive: false });
  zone.addEventListener('pointerdown', e => {
    if (e.pointerType === 'mouse' && e.target === input && e.button === 0 && !e.ctrlKey) _holdVolume();
    if (e.pointerType === 'mouse' || drag) return;
    if (!e.target.closest('button')) e.preventDefault();  // no jump to where the finger lands
    const range = { min: Number(input.min || 0), max: Number(input.max || 100), width: input.getBoundingClientRect().width };
    drag = { id: e.pointerId, onSlider: e.target === input, button: e.target.closest('button'),
             way: VolumeSwipe.start(e.clientX, e.clientY, e.timeStamp, Number(input.value), range) };  // the event's time: when the finger was there, not when a busy page heard of it
    try { zone.setPointerCapture(e.pointerId); } catch (err) { /* a synthetic pointer: the moves still come */ }
    _volumeHeld = true;
  });
  const give = (v, level) => { if (v !== null && (v !== Number(input.value) || v !== level)) setVolume(v); };  // the slider may show another level than the device has
  const move = e => {
    const at = [e.clientX, e.clientY, e.timeStamp];
    if (!VolumeSwipe.moves(drag.way, ...at)) return;  // still a tap. No tap any more after this, also while the level is not known
    const level = _levelNow();  // turned down on the device while the finger lay still: on from there
    if (level === null) return void VolumeSwipe.skip(drag.way, ...at);
    VolumeSwipe.heard(drag.way, level);
    give(VolumeSwipe.to(drag.way, ...at), level);
  };
  zone.addEventListener('pointermove', e => {
    if (!drag || e.pointerId !== drag.id) return;
    e.preventDefault();
    move(e);
  });
  const end = e => {
    if (!drag || e.pointerId !== drag.id) return;
    if (e.type === 'pointerup' && (e.clientX !== drag.way.x || e.clientY !== drag.way.y)) move(e);  // the last of its way may come only now
    const { moved, x0 } = drag.way;
    if (!moved && e.type === 'pointerup' && drag.onSlider) {  // a tap on the slider: the volume where it was tapped
      const r = input.getBoundingClientRect();
      const min = Number(input.min || 0);
      const f = Math.min(1, Math.max(0, (x0 - r.left) / (r.width || 1)));
      setVolume(Math.round(min + f * (Number(input.max || 100) - min)));
    }
    const level = moved && e.type === 'pointerup' ? _levelNow() : null;
    if (level !== null) {
      VolumeSwipe.heard(drag.way, level);
      give(VolumeSwipe.lift(drag.way, e.timeStamp), level);  // nothing is sent but for a flick
    }
    const tapped = !moved && e.type === 'pointerup' && drag.touch ? drag.button : null;
    drag = null;
    _volumeHeld = false;
    tapped?.click();
  };
  input.addEventListener('keydown', e => {
    const step = { ArrowRight: 1, ArrowUp: 1, ArrowLeft: -1, ArrowDown: -1, PageUp: 10, PageDown: -10 }[e.key];
    if (!step) return;  // with ctrl or alt too: the browser's own step would count from the slider
    e.preventDefault();
    volumeStep(step);
  });
  zone.addEventListener('pointerup', end);
  zone.addEventListener('pointercancel', end);
}

// mouse wheel over the volume: up louder, down quieter (a wheel notch is 1 step, trackpads add up).
// Also over the whole Now Playing screen (nowplaying.js).
const WHEEL_PAUSE = 60;   // ms: an event after it starts something new, a notch or a swipe
const WHEEL_NOTCH = 120;  // px: what a notch sends at most, and what a swipe on a trackpad moves for one step more

/** One event of a wheel: +1, -1 or 0 steps of volume. One notch is one step whatever the mouse sends for it: one event of 4 to some
 *  hundred px (a system makes it longer when the wheel turns fast), one in lines, or a row of small ones (smooth scrolling). A trackpad
 *  sends a row of small ones too, as long as the fingers move: a step as they start, then one for each WHEEL_NOTCH px.
 *  `w`: what is kept between two events ({ px, at, way }); `at`: the event's time in ms. */
function wheelStep(w, delta, inLines, at) {
  const starts = at - (w.at ?? -Infinity) > WHEEL_PAUSE || Math.sign(delta) === -w.way;  // or turned back
  w.at = at;
  w.way = Math.sign(delta);
  if (inLines || Math.abs(delta) >= WHEEL_NOTCH * 0.75 || (starts && Math.abs(delta) >= 3)) {
    w.px = 0;
    return -Math.sign(delta);
  }
  w.px = (starts ? 0 : w.px) + delta;
  if (Math.abs(w.px) < WHEEL_NOTCH) return 0;
  w.px -= Math.sign(w.px) * WHEEL_NOTCH;
  return -Math.sign(delta);
}

function initVolumeWheel(el = document.getElementById('np-volume-wrap')) {
  const w = { px: 0 };
  el.addEventListener('wheel', e => {
    if (!playerState?.can_volume) return;
    const box = e.target.closest?.('[data-wheel-scrolls]');  // a box with more to read (the album's details): the wheel scrolls it
    if (box && box.scrollHeight > box.clientHeight + 1) return;
    e.preventDefault();
    const step = e.deltaY ? wheelStep(w, e.deltaY, e.deltaMode > 0, e.timeStamp) : 0;  // sideways: nothing
    if (step) volumeStep(step);
  }, { passive: false });
}

// ── now-playing bar ──────────────────────────────────────

/** This page now plays on another device (chosen here, or the server answered about another one): its own queue. */
function _zoneChanged(zone) {
  WaxZone.set(zone);
  _anchor = null;
  _queueVersion = -1;
  if (queueIsOpen() && drawerTab === 'queue') setTimeout(() => _loadQueue(true, true), 0);
}

/** `sent`: the device the request was about. An answer about a device this page has left since is dropped. */
let _toldError = null;  // the player's last message, said once; null until the first state

/** What the player says went wrong without a command of this page: a track it could not play. A device that does not answer is shown otherwise. */
function _tellError(s) {
  const error = s.connected ? s.error || '' : '';
  if (error && _toldError !== null && error !== _toldError) toast(error, 'error');
  _toldError = error;
}

function _applyState(s, sent) {
  if (!s || s.renderer === undefined) return;
  if (sent !== undefined && sent !== WaxZone.get()) return;
  if (s.zone !== undefined && s.zone !== WaxZone.get()) _zoneChanged(s.zone);
  if (s.renderer?.udn !== playerState?.renderer?.udn) {  // another device: nothing meant for the one before reaches it
    clearTimeout(_volumeTimer);
    _volumeTouched = 0;
  }
  for (const [name, wish] of Object.entries(_modesWished)) if (wish.zone === WaxZone.get()) s[name] = wish.value;
  _levelAt = Date.now();
  const heard = s.track && !s.external && s.renderer?.udn === BrowserPlayer.udn ? BrowserPlayer.position() : null;
  if (heard !== null) s.position = heard;  // playing here: the page knows the position better than its last sync
  if (BrowserPlayer.untold() && s.renderer?.udn === BrowserPlayer.udn) s.playing = BrowserPlayer.playing();  // it was paused here since
  playerState = s;
  likesSaid(s);
  _tellError(s);
  Profiles.heard(s);
  BrowserPlayer.onState(s);
  _rendererLabel();
  Sleep.update(s);
  Asleep.update(s);
  _applyIncognito(!!s.incognito);
  const bar = document.getElementById('now-playing');
  const t = s.track;
  const visible = !!(s.renderer && (t || s.external || s.queue_length));
  bar.classList.toggle('hidden', !visible);
  document.body.classList.toggle('has-now-playing', visible);
  if (typeof Waveform !== 'undefined') Waveform.update(visible ? s : null);
  CoverColors.update(t);
  Podcasts.onState(s);
  Bookmarks.onState(s);
  if (typeof NowPlaying !== 'undefined') NowPlaying.update(s);
  if (!visible) {
    _markCurrentTrack();
    if (queueIsOpen() && drawerTab === 'album') loadDrawerAlbum();
    return;
  }

  const art = document.getElementById('np-art');
  const now = !t && s.external ? s.now : null;  // the device's own playback (radio, Spotify...), when it tells
  const src = t && t.art_hash ? `/art/${t.art_hash}-300.jpg` : now?.art ? `/api/player/art?v=${encodeURIComponent(now.art)}&zone=${encodeURIComponent(s.zone || '')}` : '';
  if (art.dataset.src !== src) {
    art.dataset.src = src;
    art.innerHTML = src ? `<img alt="" src="${esc(src)}" data-broken="playing" class="w-full h-full object-cover">` : '<i class="bi bi-vinyl text-xl text-outline-v"></i>';
  }
  const idleQueue = !t && !s.external;
  const title = document.getElementById('np-title');
  Marquee.text(title, t ? shownTitle(t)
    : now ? (now.title || now.source || 'Playing from another source')
    : (idleQueue ? `${s.queue_length} tracks queued` : 'Playing from another source'));
  if (!(typeof NowPlaying !== 'undefined' && NowPlaying.isOpen())) Marquee.playing(title);
  // the artist's name leads to the artist page (links.js); a tap on the rest opens the Now Playing screen
  drawLinks(document.getElementById('np-artist'), isEpisode(t) ? Podcasts.link(t) : t ? `${artistLink(t.artist)} · ${esc(t.album)}`
    : now ? [artistLink(now.artist), esc(now.source || s.renderer.name)].filter(Boolean).join(' · ')
    : esc(idleQueue ? 'Press play to start' : s.renderer.name));
  document.getElementById('np-art').onclick = t || s.external ? openNowPlaying : null;  // the cover opens the full player
  const heart = document.getElementById('np-heart');
  const likes = t && (!isEpisode(t) || Podcasts.follows(t.podcast));  // an episode: only who follows its podcast can like it
  const heartKey = likes ? `${t.id}:${t.liked}` : '';
  if (heart.dataset.key !== heartKey) {  // redraw only on change, so a click is never swallowed
    heart.dataset.key = heartKey;
    heart.innerHTML = heartKey ? heartButton(isEpisode(t) ? 'episode' : 'track', t.id, t.liked, 'text-lg', shownTitle(t)) : '';
  }

  const dur = t?.duration || now?.duration || 0;  // another source: progress shown, seeking stays with our tracks
  document.getElementById('np-seek').classList.toggle('no-track', !t?.duration);
  document.getElementById('np-seek').classList.toggle('no-length', !dur);  // live radio: nothing to show
  _anchorTo(s, dur);
  if (!_seeking) _showPosition(_expected(), dur);
  playIcon(document.getElementById('np-play'), s.playing, 'text-2xl');
  showPlayModes(s);
  document.getElementById('np-prev').disabled = !t && !s.has_previous;
  document.getElementById('np-next').disabled = !s.has_next;

  const vol = document.getElementById('np-volume');
  const volWrap = document.getElementById('np-volume-wrap');
  // keep 'hidden' (phones) and only allow the desktop layout when the device has a volume
  volWrap.classList.toggle('md:flex', !!s.can_volume && s.volume !== null);
  const max = s.max_volume || 100;
  if (vol.max !== String(max)) vol.max = max;  // the slider ends at the device's limit
  if (s.volume !== null && !_volumeHeld && Date.now() - _volumeTouched > 2000) vol.value = s.volume;  // above the limit: pinned at the end
  vol.style.setProperty('--fill', `${vol.value / max * 100}%`);
  document.getElementById('np-volume-wrap').title = max < 100 ? `Volume, up to ${max} (scroll to change)` : 'Volume (scroll to change)';

  _markCurrentTrack();
  // keep an open Up next panel in sync (track changes, edits from another phone)
  if (queueIsOpen() && drawerTab === 'queue' && s.queue_version !== _queueVersion) _loadQueue();
  if (queueIsOpen() && drawerTab === 'album') loadDrawerAlbum();
  if (typeof historyOnPlayerState === 'function') historyOnPlayerState(s);
}

/** Pause or play on a button. Drawn only when it changes: the state comes each second, and a click whose press and release fall
 *  on two different icons never reaches the button. */
/** The button says what it will do. */
function playIcon(btn, playing, size = '') {
  const does = playing ? 'Pause' : 'Play';
  if (btn.title !== does) { btn.title = does; btn.setAttribute('aria-label', does); }
  const icon = `bi ${playing ? 'bi-pause-fill' : 'bi-play-fill'} ${size}`.trim();
  if (btn.firstElementChild?.className !== icon) btn.innerHTML = `<i class="${icon}"></i>`;
}

/** Highlight the playing track in an open album page. */
function _markCurrentTrack() {
  const id = playerState?.track?.id;
  document.querySelectorAll('.track-row[data-track-id]').forEach(row => {
    const on = Number(row.dataset.trackId) === id;
    row.classList.toggle('track-current', on);
    const title = row.querySelector('[data-act="row"]');  // what takes the focus
    if (on) title?.setAttribute('aria-current', 'true');
    else title?.removeAttribute('aria-current');
  });
  Playlists.mark();
  PlayingIcon.look();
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

let _toldNoPlace = false;  // said once, until the player answers again

const POLL_PATIENCE = 10000;  // ms: an answer that never comes must not stop the page from asking again
let _polling = 0;  // answers waited for
async function pollPlayer() {
  _polling += 1;
  try {
    const sent = WaxZone.get();
    const sentAt = Date.now();
    const s = await apiGet('/api/player', POLL_PATIENCE);
    _noteServerTime(s, sentAt, Date.now());
    _toldNoPlace = false;
    _applyState(s, sent);
    _levelAt = Math.min(_levelAt, sentAt);  // an answer that took long, the computer asleep meanwhile
  } catch (e) {  // offline: keep the last state. Or no place for this browser (server/player.py NoPlace)
    if (e.status === 503 && e.said && !_toldNoPlace) {
      _toldNoPlace = true;
      toast(e.said, 'error');
    }
  } finally {
    _polling -= 1;
  }
  // a background tab only needs to notice a track change now and then
  _schedulePoll(document.hidden ? 15000 : playerState?.playing || BrowserPlayer.playing() ? 1000 : 4000);
}

document.addEventListener('visibilitychange', () => {
  if (document.hidden) return;
  _levelAt = 0;  // a hidden page hears of the device now and then only
  _schedulePoll(0);
});

function _schedulePoll(ms) {
  clearTimeout(_playerPoll);
  _playerPoll = setTimeout(pollPlayer, ms);
}

// ── queue ────────────────────────────────────────────────

let _queueVersion = -1;

const QUEUE_PATIENCE = 20000;  // ms: a change without an answer by then has failed, and the next one gets its turn

async function _queueCommand(op, body = {}) {
  const sent = WaxZone.get();
  let r, s;
  if (op === 'jump' && !playerState?.renderer && !await Asleep.hasDevice({ start: 'queue/jump', body, again: () => _queueCommand(op, body).then(s => s && _loadQueue(true)) })) return null;
  if (op === 'jump' && Asleep.far()) {
    const name = shownTitle(_queueShown?.items.find(it => (body.entry ? it.entry === body.entry : it.pos === body.pos)));
    if (await Asleep.asks({ start: 'queue/jump', body, name, again: () => _queueCommand(op, body).then(s => s && _loadQueue(true)) })) return null;
  }
  if (op === 'jump' && !await BrowserPlayer.comeHere()) return null;
  try {
    WaxZone.used();
    r = await fetch(`/api/player/queue/${op}`, {
      method: 'POST',
      headers: waxHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(body),
      signal: op === 'jump' ? undefined : AbortSignal.timeout?.(QUEUE_PATIENCE),
    });
    s = await r.json();
  } catch (e) {
    _queueVersion = -1;  // it may have been done all the same: the list is read again
    toast(failureText(e), 'error');  // no answer: said, as for the other commands
    return null;
  }
  if (!r.ok) {
    _queueVersion = -1;
    toast(s.error || 'The queue could not be changed', 'error');
    return null;
  }
  _applyState(s, sent);
  return s;
}

async function _queueAdd(body, where) {
  const s = await _inQueueTurn(() => _queueCommand('add', { ...body, where }));
  if (!s) return;
  const idle = !s.playing && !s.external;
  if (where === 'next') toast(idle ? 'Added to the queue: press play' : 'Plays next', 'success');
  else toast(idle ? 'Added to the queue: press play' : 'Added to the queue', 'success');
  if (queueIsOpen()) _loadQueue(true);
}

function queueAlbum(albumId, where) { _queueAdd({ album_id: albumId }, where); }
function queueTracks(trackIds, where) { _queueAdd({ track_ids: trackIds }, where); }

function _queueRowHtml(it, total, current = -1) {
  const key = _queueKey(it);
  const art = it.art_hash ? `<img alt="" src="/art/${esc(it.art_hash)}-300.jpg" class="w-10 h-10 rounded object-cover">` : '<div class="w-10 h-10 rounded bg-surface-low flex items-center justify-center"><i class="bi bi-vinyl text-outline-v"></i></div>';
  const episode = isEpisode(it), goesOn = episode && !it.current && Podcasts.begun(it);  // `played` of an episode: this person has heard it, not that its turn is over
  const cls = it.current ? 'current' : (it.played && !episode ? 'played' : '');
  const steps = Jam.steps(it);  // a jam: a song moves among the host's own only
  const buttons = it.current ? '' : `
${steps && !steps.some(Boolean) ? '' : `
      <button class="track-action" data-on-click="event.stopPropagation();queueMove(${key}, -1)" ${steps ? (steps[0] ? '' : 'disabled') : it.pos === 0 || it.pos === current + 1 ? 'disabled' : ''} title="${esc(say('common.move_up'))}"><i class="bi bi-chevron-up"></i></button>
      <button class="track-action" data-on-click="event.stopPropagation();queueMove(${key}, 1)" ${steps ? (steps[1] ? '' : 'disabled') : it.pos === total - 1 ? 'disabled' : ''} title="${esc(say('common.move_down'))}"><i class="bi bi-chevron-down"></i></button>`}
      <button class="track-action" data-on-click="event.stopPropagation();queueRemove(${key})" title="Remove"><i class="bi bi-x-lg"></i></button>`;
  const title = episode ? titleBeside(it) : it.title;
  return `
    <div class="queue-row ${cls}" data-entry="${it.entry ?? ''}" data-on-click="queueJump(${key})" title="Play this ${episode ? 'episode' : 'track'}">
      <span class="line-art">${art}${it.current ? PlayingIcon.html() : ''}</span>
      <div class="min-w-0">
        <p ${rowKey([title, it.artist].filter(Boolean).join(', '))} data-slide class="queue-title text-sm text-on-surface truncate${episode ? ' queue-episode' : ''}">${esc(title)}</p>
        <p class="text-xs text-on-surface-v truncate">${episode ? Podcasts.beside(Podcasts.link(it, Podcasts.follows(it.podcast), true), it, goesOn ? Podcasts.leftText(it) : '') : `${esc(it.artist)} · ${albumLink(it, true)}`}</p>
        ${goesOn ? Podcasts.bar(it) : ''}
      </div>
      <div class="flex items-center">${Jam.mark(it) || Profiles.byMark(it.by)}<span class="font-label text-xs text-outline tabular-nums px-1">${episode ? (it.duration ? fmtHours(it.duration) : '') : fmtDuration(it.duration)}</span>${buttons}</div>
    </div>`;
}

/** `opened`: the list is looked at anew, from what plays. Else it stays where it was scrolled to. */
async function _loadQueue(force = false, opened = false) {
  const zone = WaxZone.get();
  let q;
  try {
    q = await apiGet('/api/player/queue', POLL_PATIENCE);
  } catch (e) {
    return false;  // the list stays; the next state that tells of a change asks again
  }
  if (WaxZone.get() !== zone) return false;  // of the device before: the one chosen since is asked too
  if (!force && q.version === _queueVersion) return true;
  _queueVersion = q.version;
  _queueShown = q;
  Jam.queue(q);
  const list = document.getElementById('queue-list');
  if (!q.items.length) {
    list.innerHTML = '<div class="text-center py-10 text-outline"><i class="bi bi-music-note-list text-4xl text-outline-v block mb-3"></i>The queue is empty. Use “Play next” or “Add to queue” on an album or a track.</div>';
    return true;
  }
  // the future only: what was played is in the History tab
  const items = q.items.filter(it => q.index < 0 || it.pos >= q.index);
  const upcoming = items.filter(it => it.pos > q.index).length;
  const total = q.items.length;
  _queueTracks = items.map(it => it.id);
  const more = '<button id="queue-more" class="queue-more" data-on-click="_queueMenu(this)" title="More" aria-label="Save or clear what comes next" aria-haspopup="menu" aria-expanded="false"><i class="bi bi-three-dots"></i></button>';
  let html = '';
  let last = null;
  items.forEach(it => {
    if (it.pos === q.index) html += '<div class="queue-section">Now playing</div>';
    if (it.pos === q.index + 1) html += `<div class="queue-section"><span>Up next · ${upcoming}</span>${more}</div>`;
    if (q.index < 0 && it.pos === 0) html += `<div class="queue-section"><span>Queued · ${items.length}</span>${more}</div>`;
    if (it.disc_name && (it.album_id !== last?.album_id || it.disc_no !== last?.disc_no)) {  // a set or a box set: which disc plays next
      html += `<div class="queue-disc">Disc ${it.disc_no}${_discTitle(it.disc_name, it.album) ? ` · ${esc(it.disc_name)}` : ''}</div>`;
    }
    last = it;
    html += _queueRowHtml(it, total, q.index);  // nothing moves above the current track: that is the past
  });
  const held = holdPlace(list, () => Keys.keep(list, () => { list.innerHTML = html; }));
  PlayingIcon.look();
  if (opened || !held) list.querySelector('.queue-row.current')?.scrollIntoView({ block: 'nearest' });
  return true;
}

/** How far somebody got in an episode has changed (podcasts.js): that is no change of the queue, which does not tell of it. */
function queuePlacesChanged() {
  if (queueIsOpen() && drawerTab === 'queue' && _queueShown?.items.some(isEpisode)) _loadQueue(true);
}

let _queueTracks = [];  // what plays and what comes next, as the list shows it

/** Beside what it is about: everything after the current track, for Clear. */
function _queueMenu(el) {
  PopMenu.toggle(el, 'queue', () => [
    ...(_queueTracks.length ? [{ name: 'Save as a playlist', icon: 'bi-music-note-list', run: () => Playlists.save(_queueTracks) }] : []),
    { name: 'Clear what comes next', icon: 'bi-trash3', run: () => clearUpcoming() },
  ]);
}

function queueIsOpen() {
  return document.body.classList.contains('queue-open');
}

/** The button of what the drawer shows is lit: the bookmarks have one of their own (history.js too). */
function litDrawer() {
  const open = queueIsOpen(), marks = drawerTab === 'marks';
  document.getElementById('np-queue').classList.toggle('active', open && !marks);
  for (const id of ['np-queue', 'npf-queue']) document.getElementById(id).setAttribute('aria-expanded', String(open && !marks));
  document.getElementById('npf-marks-open').setAttribute('aria-expanded', String(open && marks));
  Jam.drawer();
}

let _queueOpener = null;  // what had the focus when the drawer opened

function _setQueueOpen(open) {
  document.body.classList.toggle('queue-open', open);
  document.getElementById('queue-drawer').setAttribute('aria-hidden', String(!open));
  const btn = document.getElementById('np-queue');
  litDrawer();
  if (open) {
    _queueOpener = document.activeElement;
    requestAnimationFrame(() => Keys.goTo(document.querySelector(drawerTab === 'marks' ? '#marks-title' : '.drawer-tab.active'), true));  // once it can be seen
  } else if (document.getElementById('queue-drawer').contains(document.activeElement)) {
    Keys.goTo(_queueOpener?.isConnected ? _queueOpener : btn, true);
  }
}

function openQueue() {
  _setQueueOpen(true);
  loadDrawerTab();
}

function closeQueue() {
  _setQueueOpen(false);
  if (drawerTab === 'marks') setDrawerTab(localStorage.getItem('wp.drawerTab'));  // it opens as it was before
}

function toggleQueue() {
  if (queueIsOpen()) closeQueue();
  else openQueue();
}

document.addEventListener('keydown', e => {
  // Escape closes a dialog first (album, device picker), then the drawer
  if (e.key === 'Escape' && queueIsOpen() && !AppModal.top()) closeQueue();
});

// The server takes a place in the queue, and each change moves the places after it. So a tap is about an entry, by its lasting number, and one change
// waits for the one before: its place is looked up in the queue as that one left it. The number goes with it: another device may have changed the queue just now.
let _queueShown = null;  // the queue as the server last gave it: { index, items }
let _queueTurn = Promise.resolve();

/** Runs `change` when those before it are over; gives its answer. Not for another device than the one that was chosen when it was tapped. */
function _inQueueTurn(change) {
  const zone = WaxZone.get();
  const mine = _queueTurn.then(() => (WaxZone.get() === zone ? change() : void toast('Another device was chosen: its queue was not changed')));
  _queueTurn = mine.catch(() => {});  // said already
  return mine;
}

const _queueKey = it => it.entry || it.pos;  // another server's queue may come without

function _queueChange(op, key, by = 0) {
  return _inQueueTurn(async () => {
    const zone = WaxZone.get();
    if (_queueVersion !== playerState?.queue_version && !await _loadQueue(true)) return zone === WaxZone.get() ? toast(UNREACHABLE, 'error') : undefined;  // changed elsewhere, or the last answer was lost
    const { items, index } = _queueShown;
    const it = items.find(i => _queueKey(i) === key);
    if (!it) return;  // gone meanwhile
    const to = it.pos + by;
    if (by && (to <= index || to >= items.length)) return;  // tapped once more than there are places
    const which = { pos: it.pos, ...(it.entry ? { entry: it.entry } : {}) };
    if (op === 'jump') {  // moves nobody's place, and may take long, a device that wakes up: the next change, or the right track after a wrong tap, goes at once
      _queueCommand(op, which).then(s => s && _loadQueue(true)).catch(() => {});
      return;
    }
    if (await _queueCommand(op, by ? { ...which, to } : which)) await _loadQueue(true);
  });
}

const queueJump = key => _queueChange('jump', key);
const queueMove = (key, by) => _queueChange('move', key, by);
const queueRemove = key => _queueChange('remove', key);
async function clearUpcoming() {
  if (await _inQueueTurn(() => _queueCommand('clear'))) {
    toast('Cleared what comes next');
    _loadQueue(true);
  }
}

Acts.add({
  _queueMenu, closeQueue, cycleRepeat, openRendererPicker, playAlbum, playFromTrack, playNext, playPrevious, playTracks, queueAlbum, queueJump,
  queueMove, queueRemove, queueTracks, searchRenderers, selectRenderer, selectThisBrowser, setVolume, toggleIncognito, togglePlay, toggleQueue,
  toggleShuffle, volumeStep,
});
