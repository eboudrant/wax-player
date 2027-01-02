// ─────────────────────────────────────────────────────────────────
//  SETTINGS: music folders to scan (several allowed), rescan, the theme, queue per device or shared, volume limit per device.
//  The page is a list of categories and a page each (SettingsNav, at the end): every render here also writes its row's summary.
// ─────────────────────────────────────────────────────────────────

let _browsePath = '';

async function renderSettings() {
  renderThemeSetting();  // everybody's: it waits for nothing
  await Admins.ready();
  if (!Admins.ok()) {  // the rest is an admin's
    Admins.renderNote(Profiles.list(), Profiles.me());
    return;
  }
  _renderFolders();
  Profiles.renderSettings();
  renderDeviceSettings();
  renderHistorySettings();
  renderDiscogsSettings();
  Outside.render();
  renderExperiments();
  Labels.look();
  renderBackupSettings([], true);
  renderDuplicates();
  renderMoved();
  AlbumSets.renderSummary();
  Updates.render().then(Updates.opened);
}

/** The folders and the last scan. When they cannot be read, the other pages of Settings are there all the same. */
async function _renderFolders() {
  let s;
  try {
    s = await apiGet('/api/libraries');
  } catch (e) {
    document.getElementById('settings-folders').innerHTML = '<p class="text-danger">Could not load the folders.</p>';
    return;
  }
  const only = s.folders.length === 1;
  document.getElementById('settings-folders').innerHTML = s.folders.map(f => `
    <div class="flex items-center gap-3 bg-surface-low rounded-lg px-4 py-3">
      <i class="bi ${f.available ? 'bi-folder2-open text-primary' : 'bi-exclamation-triangle text-amber'} text-xl"></i>
      <div class="flex-1 min-w-0">
        <p class="font-mono text-sm text-on-surface break-all">${esc(f.display)}</p>
        <p class="text-xs text-outline">${f.tracks.toLocaleString()} tracks${f.primary ? ' · primary folder' : ` · @${esc(f.name)}`}${f.available ? '' : ' · <span class="text-amber">not available right now, its tracks are kept</span>'}</p>
      </div>
      <button class="btn-ghost-new" ${Locked.html(only && 'The library needs at least one folder. Add another one first.')} data-name="${esc(f.name)}" data-on-click="removeFolder(this.dataset.name, this)">
        <i class="bi bi-x-lg"></i> Remove</button>
    </div>`).join('');
  const tracks = s.folders.reduce((n, f) => n + (f.tracks || 0), 0);
  SettingsNav.summary('folders', `${_count(s.folders.length, 'folder')} · ${tracks.toLocaleString()} tracks`);
  _renderScanSummary(s.scan);
}

// ── listening history: size and limit ────────────────────

const _ROW_BYTES = 360;  // server/history.py ROW_BYTES

async function renderHistorySettings() {
  let u;
  try {
    u = await apiGet('/api/history/usage');
  } catch (e) {
    document.getElementById('history-usage').textContent = 'Could not read the history.';
    return;
  }
  const since = u.first ? `, since ${new Date(u.first * 1000).toLocaleDateString(undefined, { month: 'long', year: 'numeric' })}` : '';
  document.getElementById('history-usage').textContent = `${u.listens.toLocaleString()} listens${since} · ${fmtSize(u.bytes)}`;
  SettingsNav.summary('history', `${u.listens.toLocaleString()} listens · ${u.limit_mb ? `up to ${u.limit_mb} MB` : 'no limit'}`);
  const listens = mb => Math.floor(mb * 1e6 / _ROW_BYTES / 1000) * 1000;
  const select = document.getElementById('history-limit');
  select.innerHTML = u.limits_mb.map(mb => `<option value="${mb}">${mb ? `${mb} MB (about ${listens(mb).toLocaleString()} listens)` : 'No limit'}</option>`).join('');
  select.value = String(u.limit_mb);
  select.dataset.current = String(u.limit_mb);
  select.dataset.listens = String(u.listens);
}

async function setHistoryLimit(select) {
  const mb = Number(select.value);
  const keep = mb ? Math.floor(mb * 1e6 / _ROW_BYTES) : Infinity;
  const count = Number(select.dataset.listens || 0);
  if (count > keep && !confirm(`This removes your ${(count - keep).toLocaleString()} oldest listens. Continue?`)) {
    select.value = select.dataset.current;
    return;
  }
  try {
    await _filesPost('/api/history/limit', { mb });
    toast(mb ? `History kept to ${mb} MB` : 'No limit on the history', 'success');
  } catch (e) {
    toast(e instanceof TypeError ? 'Could not change the limit' : e.message, 'error');  // TypeError: no answer at all
  }
  renderHistorySettings();
}

// ── devices: one line each (a summary), opened with a tap: max volume, levelling, meters ──

const _OPEN_DEVICES = 'wp.settingsOpenDevices';  // the devices opened in this browser
let _deviceCount = 0;

function _openDevices() {
  try {
    return new Set(JSON.parse(localStorage.getItem(_OPEN_DEVICES) || '[]'));
  } catch (e) {
    return new Set();
  }
}

/** A device opened or closed: kept, so the list looks the same after a save (it is drawn again) or another visit. */
document.addEventListener('toggle', e => { if (e.target.matches?.('.settings-device')) _deviceToggled(e.target); }, true);
function _deviceToggled(el) {
  const open = _openDevices();
  if (el.open) open.add(el.dataset.udn);
  else open.delete(el.dataset.udn);
  try { localStorage.setItem(_OPEN_DEVICES, JSON.stringify([...open])); } catch (e) { /* private mode */ }
}

function _deviceSummary(d) {
  const m = d.meters || { delay_ms: 0 };
  const c = _can(d);
  return [c.volume ? VOLUME_OFF[c.volume].short : d.max_volume >= 100 ? 'No volume limit' : `Max volume ${d.max_volume}`,
    c.levelling ? '' : `levelling ${d.levelling ? 'on' : 'off'}`,
    `meters ${_delayLabel(m.delay_ms)}`, d.power ? (d.idle_sleep ? `sleeps after ${d.idle_sleep} min` : 'never sleeps') : ''].filter(Boolean).join(' · ');
}

// ── what the device can do (server/capabilities.py): "" is "it can", else why not ──
const _can = d => ({ volume: '', levelling: '', ...d.capabilities });
const VOLUME_OFF = {
  none: { short: 'No volume control', text: 'This device has no volume to change from here: use the amplifier it plays through.' },
  off: { short: 'Volume off in the device', text: "Volume is turned off in this device's own settings. Turn it on there to change it from here." },
  refused: { short: 'Volume does not change', text: 'This device did not take a volume change. It may be turned off in its own settings.' },
};

function _maxVolumeHtml(d) {
  const off = VOLUME_OFF[_can(d).volume];
  if (off) {
    return `
        <div data-part="max" class="flex flex-wrap items-center gap-x-4 gap-y-2 pt-2 border-t border-outline-v/20 text-xs text-outline">
          <span class="flex-1 min-w-[10rem]"><span class="text-sm text-on-surface">Volume</span> · ${esc(off.text)}</span>
          ${_can(d).volume === 'refused' ? '<button class="text-primary hover:underline" data-udn="' + esc(d.udn) + '" data-on-click="tryVolumeAgain(this.dataset.udn)">Try again</button>' : ''}
        </div>`;
  }
  return `
        <div data-part="max" class="flex flex-wrap items-center gap-x-4 gap-y-2 pt-2 border-t border-outline-v/20 text-xs text-outline">
          <span class="flex-1 min-w-[10rem]"><span class="text-sm text-on-surface">Max volume</span> · the device's own knob and app can still go higher</span>
          <label class="flex items-center gap-3">
            <input type="range" min="5" max="100" step="5" value="${d.max_volume}" class="np-volume w-32" style="--fill:${d.max_volume}%"
              data-udn="${esc(d.udn)}" data-on-input="_showMaxVolume(this)" data-on-change="saveMaxVolume(this)" aria-label="Max volume for ${esc(d.name)}">
            <span class="w-14 text-on-surface tabular-nums" data-max-label>${d.max_volume >= 100 ? 'No limit' : d.max_volume}</span>
          </label>
        </div>`;
}

async function tryVolumeAgain(udn) {
  try {
    await _filesPost('/api/renderers/volume_again', { udn });
    toast('Change the volume to try it');
  } catch (e) {
    toast(String(e.message), 'error');
  }
  renderDeviceSettings();
  if (typeof pollPlayer === 'function') pollPlayer();
}

async function renderDeviceSettings() {
  const box = document.getElementById('settings-devices');
  let r;
  try {
    r = await apiGet('/api/renderers');
  } catch (e) {
    box.innerHTML = '<p class="text-danger">Could not load the devices.</p>';
    return;
  }
  _deviceCount = r.renderers.length;
  _showQueueMode(r.queue_auto ? 'auto' : r.queue_mode);
  if (!r.renderers.length) {
    box.innerHTML = '<p class="text-sm text-outline">No device found yet.</p>';
    return;
  }
  const open = _openDevices();
  box.innerHTML = r.renderers.map(d => `
    <details class="settings-device bg-surface-low rounded-lg" data-udn="${esc(d.udn)}" ${open.has(d.udn) ? 'open' : ''}>
      <summary class="flex items-center gap-4 px-4 py-3">
        <i class="bi ${DeviceKinds.icon(DeviceKinds.of(d))} text-xl text-primary"></i>
        <span class="flex-1 min-w-0">
          <span class="block text-sm text-on-surface">${esc(d.name)} <span class="text-xs text-outline">${esc([d.manufacturer, d.model].filter(Boolean).join(' '))}</span></span>
          <span class="block text-xs text-outline" data-device-summary>${esc(_deviceSummary(d))}</span>
        </span>
        <i class="bi bi-chevron-down settings-device-chev"></i>
      </summary>
      <div class="px-4 pb-3">
        ${_maxVolumeHtml(d)}
        ${_idleSleepHtml(d)}
        ${_levellingHtml(d)}
        ${_meterSettingsHtml(d)}
        ${DeviceTest.settingsHtml(d)}
      </div>
    </details>`).join('');
}

// ── sleep when idle, for a device with a standby (server/player.py _sleep_if_idle) ──
const IDLE_SLEEP = [0, 10, 20, 30, 60, 120];

function _idleSleepHtml(d) {
  if (!d.power) return '';
  return `
    <div data-part="idle" class="flex flex-wrap items-center gap-x-4 gap-y-2 pt-2 mt-2 border-t border-outline-v/20 text-xs text-outline">
      <span class="flex-1 min-w-[10rem]"><span class="text-sm text-on-surface">Sleep when idle</span> · after this long with nothing playing, paused included</span>
      <select class="settings-select" data-udn="${esc(d.udn)}"
        data-on-change="saveIdleSleep(this.dataset.udn, Number(this.value))" aria-label="Sleep when idle: ${esc(d.name)}">
        ${IDLE_SLEEP.map(m => `<option value="${m}" ${m === d.idle_sleep ? 'selected' : ''}>${m ? `${m} min` : 'Never'}</option>`).join('')}
      </select>
    </div>`;
}

async function saveIdleSleep(udn, minutes) {
  try {
    await _filesPost('/api/renderers/idle_sleep', { udn, minutes });
    toast(minutes ? `Sleeps after ${minutes} min with nothing playing` : 'Never goes to sleep by itself', 'success');
  } catch (e) {
    toast(String(e.message), 'error');
  }
  renderDeviceSettings();
}

// ── volume levelling between albums, per device (server/levelling.py) ──

function _levellingHtml(d) {
  const udn = esc(d.udn);
  const off = _can(d).levelling;
  if (off) {
    return `
      <div data-part="levelling" class="w-full flex flex-wrap items-center gap-x-6 gap-y-1 pt-2 mt-2 border-t border-outline-v/20 text-xs text-outline">
        <span class="font-label uppercase tracking-[0.12em] font-bold text-primary-dim">Levelling</span>
        <span>${off === 'volume' ? 'Volume levelling between albums needs a volume that can be changed from here.'
          : 'Volume levelling between albums is not available: this device does not tell its volume in dB.'}</span>
      </div>`;
  }
  return `
      <div data-part="levelling" class="w-full flex flex-wrap items-center gap-x-6 gap-y-1 pt-2 mt-2 border-t border-outline-v/20 text-xs text-outline">
        <span class="font-label uppercase tracking-[0.12em] font-bold text-primary-dim">Levelling</span>
        <label class="flex items-center gap-2" title="Each album plays at about the same loudness: the device's volume is turned up or down between albums (the files are not changed)">
          <input type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0" ${d.levelling ? 'checked' : ''}
            data-udn="${udn}" data-on-change="saveLevelling(this.dataset.udn, this.checked)">
          <span>Volume levelling between albums</span>
        </label>
        <span>Album gain, from ReplayGain tags or measured (EBU R128); never above the max volume.</span>
      </div>`;
}

async function saveLevelling(udn, on) {
  try {
    const r = await fetch('/api/renderers/levelling', { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ udn, on }) });
    if (!r.ok) throw new Error((await r.json()).error || r.status);
    toast(on ? 'Levelling on: from the next album' : 'Levelling off: your own volume is back', 'success');
  } catch (e) {
    toast(String(e.message || 'Could not save'), 'error');
  }
  renderDeviceSettings();
  if (typeof pollPlayer === 'function') pollPlayer();
}

// ── VU meters of the Now Playing screen, per device (server/renderers.py meter_settings) ──

function _delayLabel(ms) {
  return ms === 0 ? 'in step' : ms > 0 ? `${ms} ms later` : `${-ms} ms earlier`;
}

function _meterSettingsHtml(d) {
  const m = d.meters || { delay_ms: 0 };
  const udn = esc(d.udn);
  return `
      <div data-part="meters" class="w-full flex flex-wrap items-center gap-x-6 gap-y-2 pt-2 mt-2 border-t border-outline-v/20 text-xs text-outline">
        <span class="font-label uppercase tracking-[0.12em] font-bold text-primary-dim">Meters</span>
        <label class="flex items-center gap-3" title="Move the needles later or earlier to match what you hear (the device keeps some sound before playing it)">
          <span>Timing</span>
          <input type="range" min="-1000" max="1000" step="10" value="${m.delay_ms}" class="np-volume w-32" style="--fill:${(m.delay_ms + 1000) / 20}%"
            data-udn="${udn}" data-on-input="_showMeterDelay(this)" data-on-change="meterDelayMoved(this)" aria-label="Meter timing for ${esc(d.name)}">
          <span class="w-24 text-on-surface tabular-nums" data-delay-label>${_delayLabel(m.delay_ms)}</span>
        </label>
        <button class="text-primary hover:underline" data-udn="${udn}" data-name="${esc(d.name)}" data-on-click="Calibration.open(this.dataset.udn, this.dataset.name)"
          title="Play a click on this device and tap along: the timing is measured"><i class="bi bi-hand-index"></i> Calibrate…</button>
        <label class="flex items-center gap-3" title="How far the needles go: lower it when they sit higher than the device's own meters, raise it when they sit lower">
          <span>Sensitivity</span>
          <input type="range" min="50" max="130" step="5" value="${m.sensitivity ?? 100}" class="np-volume w-32" style="--fill:${_sensitivityFill(m.sensitivity ?? 100)}"
            data-udn="${udn}" data-on-input="_showMeterSensitivity(this)" data-on-change="meterSensitivityMoved(this)" aria-label="Meter sensitivity for ${esc(d.name)}">
          <span class="w-10 text-on-surface tabular-nums" data-sensitivity-label>${m.sensitivity ?? 100}%</span>
        </label>
        <label class="flex items-center gap-2 ${['blue', 'amber', 'silver'].includes(WaxDesign.token(null, 'meter-face')) ? '' : 'hidden'}" title="The amplifier's rated power per channel: the watts scale of the meters that have one (this power at 0 dB)">
          <span>Rated power</span>
          <input type="number" min="1" max="5000" step="1" value="${m.power_w || 150}" class="w-20 bg-surface border border-outline-v/40 rounded-md text-xs text-on-surface py-0.5 px-2"
            data-udn="${udn}" data-on-change="saveMeterPower(this)" aria-label="Rated power for ${esc(d.name)}">
          <span>W</span>
        </label>
        <span class="w-full" title="0 dB on the dial is digital full scale: mastered music swings around the middle, short of the red">The needles show the music's own level: the volume plays no part.</span>
      </div>`;
}

function _showMeterDelay(input) {
  const ms = Number(input.value);
  input.style.setProperty('--fill', `${(ms + 1000) / 20}%`);
  input.closest('label').querySelector('[data-delay-label]').textContent = _delayLabel(ms);
}

const _sensitivityFill = v => `${((v - 50) / 80) * 100}%`;

function _showMeterSensitivity(input) {
  input.style.setProperty('--fill', _sensitivityFill(Number(input.value)));
  input.closest('label').querySelector('[data-sensitivity-label]').textContent = `${input.value}%`;
}

const saveMeterDelay = i => saveMeterSettings(i.dataset.udn, { delay_ms: Number(i.value) }, i);
const saveMeterSensitivity = i => saveMeterSettings(i.dataset.udn, { sensitivity: Number(i.value) }, i);
function saveMeterPower(input) {
  input.value = Math.max(1, Math.min(5000, Math.round(Number(input.value) || 150)));
  saveMeterSettings(input.dataset.udn, { power_w: Number(input.value) });
}

async function saveMeterSettings(udn, changes, input = null) {
  try {
    const r = await fetch('/api/renderers/meters', { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ udn, ...changes }), keepalive: true });
    const body = await r.json();
    if (!r.ok) throw new Error(body.error || r.status);
    if (input && !input.isConnected) renderDeviceSettings();  // drawn meanwhile, with the value of before
  } catch (e) {
    toast(String(e.message || 'Could not save'), 'error');
    renderDeviceSettings();  // as it was; once saved, the page shows it already and the focus stays
  }
  if (typeof pollPlayer === 'function') pollPlayer();  // the Now Playing screen takes it at once
}

// ── appearance: the theme of who listens here (server/appearance.py, static/wax-design/theme.js) ──

function renderThemeSetting() {
  const select = document.getElementById('theme-select');
  if (!select) return;
  select.innerHTML = WaxDesign.themes.map(t => `<option value="${t.id}">${esc(t.name)}</option>`).join('');
  select.value = WaxDesign.theme();
  const size = document.getElementById('text-size-select');
  if (size) {
    size.innerHTML = WaxDesign.textSizes.map(s => `<option value="${s.id}">${esc(s.name)}</option>`).join('');
    size.value = WaxDesign.textSize();
  }
  // the meters' look, for a theme that has two (meter-faces.js): the row shows for that theme only
  const faces = MeterFaces.choice();
  const row = document.getElementById('settings-meter-look');
  const look = document.getElementById('meter-look-select');
  if (row && look) {
    row.classList.toggle('hidden', faces.length < 2);
    look.innerHTML = faces.map(f => `<option value="${f}">${f === 'dark' ? 'Dark' : f === 'light' ? 'Light' : esc(f)}</option>`).join('');
    look.value = faces.includes(MeterFaces.look()) ? MeterFaces.look() : faces[0] || '';
  }
  const cover = document.getElementById('cover-colors-select');
  if (cover) {
    cover.innerHTML = CoverColors.names.map(n => `<option value="${n.id}">${esc(n.name)}</option>`).join('');
    cover.value = CoverColors.level();
  }
  const theme = WaxDesign.themes.find(t => t.id === WaxDesign.theme());
  const text = WaxDesign.textSizes.find(t => t.id === WaxDesign.textSize());
  const meters = faces.length > 1 ? ` · ${MeterFaces.look()} meters` : '';
  SettingsNav.summary('appearance', `${theme ? theme.name : ''}${meters} · ${text ? text.name.toLowerCase() : ''} text`);
}

let appearanceChoices = 0;  // goes up as a choice is made here and as it is saved: a status asked for before does not undo it (pollStatus)

/** The meters' look, kept on the server with the theme: every page follows with its next status. */
async function setMeterLook(select) {
  const before = MeterFaces.look();
  MeterFaces.setLook(select.value);
  appearanceChoices++;
  try {
    await apiPost('/api/settings/theme', { meters: select.value });
  } catch (e) {
    MeterFaces.setLook(before);
    toast('Could not change the meters', 'error');
  }
  appearanceChoices++;
}

/** How much of the cover's colour the player takes: this profile's, kept on the server with the theme. */
async function setCoverColors(select) {
  const before = CoverColors.level();
  CoverColors.setLevel(select.value);
  appearanceChoices++;
  try {
    await apiPost('/api/settings/theme', { cover_colors: select.value });
  } catch (e) {
    CoverColors.setLevel(before);
    renderThemeSetting();
    toast("Could not change the cover's colour", 'error');
  }
  appearanceChoices++;
}

document.addEventListener('wx-textsizechange', () => renderThemeSetting());

/** The text size of this browser only (static/wax-design/theme.js): nothing is sent to the server. */
function setTextSizeSetting(select) {
  WaxDesign.setTextSize(select.value);
}

async function setTheme(select) {
  const before = WaxDesign.theme();
  WaxDesign.apply(select.value);  // at once; every other page follows with its next status
  const choice = ++appearanceChoices;
  try {
    const now = await apiPost('/api/settings/theme', { theme: select.value });
    if (now?.cover_colors && choice === appearanceChoices) _seenCoverColors(now.cover_colors);  // a theme may start with less of the cover's colour
  } catch (e) {
    WaxDesign.apply(before);
    toast('Could not change the theme', 'error');
  }
  appearanceChoices++;
}

document.addEventListener('wx-themechange', () => {
  renderThemeSetting();
  if (document.getElementById('settings-devices')?.children.length) renderDeviceSettings();  // the rated power is for meters with watts
});

// ── queue: one per device or one for every device (like Spotify), server/player.py zones ──

const _QUEUE_MODE_HELP = {
  auto: 'Shows what plays at home. A phone, tablet or browser that plays music itself stays on its own.',
  device: 'Each device has its own queue, and each browser chooses the device it plays on. A browser playing for itself is seen only there. Choosing another device while music plays takes the music along, unless that device is already playing.',
  shared: 'Like Spotify: one queue and one current device at home for everybody. Choosing another one moves the queue there, playing or paused. A phone, tablet or browser is seen only by itself: who plays there has a queue of their own.',
};

function _showQueueMode(mode) {
  const select = document.getElementById('queue-mode');
  if (!select || !mode) return;
  select.value = mode;
  document.getElementById('queue-mode-help').textContent = _QUEUE_MODE_HELP[mode] || '';
  SettingsNav.summary('devices', `${_deviceCount ? _count(_deviceCount, 'device') : 'No device found yet'} · ${{ auto: 'automatic queue', shared: 'one queue for every device' }[mode] || 'a queue per device'}`);
}

async function setQueueMode(select) {
  try {
    const r = await apiPost('/api/settings/queue_mode', { mode: select.value });
    const mode = r.queue_auto ? 'auto' : r.queue_mode;
    _showQueueMode(mode);
    toast({ auto: 'Queue: automatic', shared: 'One queue for every device' }[mode] || 'A queue per device', 'success');
    if (typeof _schedulePoll === 'function') _schedulePoll(0);
  } catch (e) {
    toast('Could not change the queue setting', 'error');
    renderDeviceSettings();
  }
}

function _showMaxVolume(input) {
  input.style.setProperty('--fill', `${input.value}%`);
  input.parentElement.querySelector('[data-max-label]').textContent = Number(input.value) >= 100 ? 'No limit' : input.value;
}

async function saveMaxVolume(input) {
  try {
    await _filesPost('/api/renderers/max_volume', { udn: input.dataset.udn, max_volume: Number(input.value) });
    input.defaultValue = input.value;
    toast(Number(input.value) >= 100 ? 'No volume limit' : `Volume limited to ${input.value}`);
    if (typeof _schedulePoll === 'function') _schedulePoll(0);  // the slider picks up the new limit
  } catch (e) {
    toast(e instanceof TypeError ? 'Could not save the limit' : e.message, 'error');  // TypeError: no answer at all
    input.value = input.defaultValue;  // the limit that is kept
    _showMaxVolume(input);
  }
}

/** Settings > Experimental: what is tried out, each off until it is turned on here. `path`: GET and POST /api/settings/<path>. */
const EXPERIMENTS = [
  { path: 'podcasts', box: 'settings-podcasts', name: 'Podcasts', says: 'Adds a Podcasts tab to the Library.', done: s => Podcasts.chosen(s.on && !s.off) },
  { path: 'radio', box: 'settings-radio', name: say('radio.radio'), says: say('radio.switch_about'), maybe: true, done: s => Radio.chosen(s.on && !s.off) },
  { path: 'jam', box: 'settings-jam', name: 'A jam with friends', says: 'Guests scan a code and add songs from their browser, with no account. They can search your music, not play or download it. They see what plays and who added it.', done: () => pollStatus() },
  // only some servers have it: its box stays hidden on the others
  { path: 'lyrics', box: 'settings-lyrics', name: 'Lyrics', says: 'Lyrics provided in the library.', more: _lyricsFound, maybe: true, done: s => { _lyricsAsked(s.on); pollStatus(); _schedulePoll(0); } },
];
/** "1,200 of 12,000 tracks have lyrics" */
function _lyricsFound(s) {
  if (!s.on) return '';
  const n = (s.synced || 0) + (s.plain || 0);
  if (n) return `${n.toLocaleString()} of ${s.tracks.toLocaleString()} tracks ${n === 1 ? 'has' : 'have'} lyrics`;
  return _scanRuns || _lyricsWait ? LOOKING : 'No lyrics files found';
}
const LOOKING = 'Looking for lyrics files';
let _scanRuns = false;
let _lyricsWait = null;  // somebody turned them on, and the scan for it has not ended: {finished: when the one before did, at, ran}
/** Turned on or off: a screen reader is told that they are looked for, and once how many there are. Never when the page is opened. */
function _lyricsAsked(on) {
  _lyricsWait = on ? { finished: _lastScanFinished, at: Date.now(), ran: false } : null;
  _lyricsTell(on ? LOOKING : '');
  if (!on) return;
  _lyricsLine(LOOKING);
  _syncAskedAt = Date.now();  // the scan begins in a moment: the status is asked for more often until then
}
const _lyricsTell = words => { document.getElementById('settings-lyrics-says').textContent = words; };
/** Only the line changes: the switch beside it may have the focus. */
function _lyricsLine(words) {
  const line = document.querySelector('#settings-lyrics [data-more]');
  if (line) line.textContent = words;
}
/** A scan began or ended (init.js): how many have lyrics is another number now. `finished`: when the last one ended. */
async function lyricsScanned(runs, finished) {
  const wait = _lyricsWait;
  if (wait) wait.ran ||= runs;
  // a short scan is over between two looks; and one that never comes is not waited for
  const over = wait && !runs && (wait.ran || (finished || 0) !== wait.finished || Date.now() - wait.at > 20000);
  if (_scanRuns === runs && !over) return;
  _scanRuns = runs;
  if (over) _lyricsWait = null;
  if (!_experimentsOn.lyrics || (!over && !location.hash.startsWith('#settings'))) return;
  try {
    const words = _lyricsFound(await apiGet('/api/settings/lyrics'));
    _lyricsLine(words);
    const told = document.getElementById('settings-lyrics-says').textContent;  // '': nobody turned them on here. A later scan may find what this one had not
    if (told && told !== words && !_lyricsWait && _experimentsOn.lyrics) _lyricsTell(words);
  } catch (e) {  // the line stays as it was, and what is waited for is asked at the next look
    if (over && !_lyricsWait && _experimentsOn.lyrics) _lyricsWait = wait;
  }
}
/** Settings > Wax Everywhere: off until it is turned on, as those above, but here to stay. */
const SMALL_STREAM = { path: 'small_stream', box: 'settings-small-stream', name: 'Compressed music away from home', says: 'Away from home, lossless music is sent compressed, as MP3 at 256 kbit/s: far less data. At home nothing changes.' };
const _switches = [...EXPERIMENTS, SMALL_STREAM];
const _experimentsOn = {};

async function renderExperiments() {
  await Promise.all(_switches.map(async x => {
    try {
      _showExperiment(x, await apiGet(`/api/settings/${x.path}`));
    } catch (e) {
      if (x.maybe && e.status === 404) return;
      document.getElementById(x.box).innerHTML = '<p class="text-danger">Could not load this setting.</p>';
    }
  }));
}

/** Why it cannot be turned on, in the server's words. What it names of the settings leads there. */
const _whyOff = off => esc(off).replace('Wax Everywhere', '<a class="update-link" href="#settings/outside">Wax Everywhere</a>');

function _showExperiment(x, s) {
  if (s.built === false) return;  // not even named: its box stays hidden
  const box = document.getElementById(x.box), focused = box.contains(document.activeElement);
  box.classList.remove('hidden');
  box.innerHTML = `
    <label class="flex items-center gap-4">
      <span class="flex-1 text-sm text-on-surface">${x.name}<span class="block text-xs text-outline mt-0.5">${x.says}</span>${s.off ? `<span class="block text-xs text-on-surface mt-1">${_whyOff(s.off)}</span>` : ''}${x.more?.(s) ? `<span class="block text-xs text-on-surface mt-1.5" data-more>${x.more(s)}</span>` : ''}</span>
      <input type="checkbox" role="switch" class="wx-switch" ${s.on ? 'checked' : ''} ${Locked.html(!s.on && s.off)} data-on-change="setExperiment(this, '${x.path}')">
    </label>`;
  if (focused) box.querySelector('input').focus();
  if (!EXPERIMENTS.includes(x)) return;
  _experimentsOn[x.path] = s.on;
  const n = Object.values(_experimentsOn).filter(Boolean).length;
  SettingsNav.summary('experimental', n ? `${n} turned on` : 'Nothing turned on');
}

async function setExperiment(input, path) {
  const x = _switches.find(x => x.path === path);
  if (!x) return;
  try {
    const s = await _filesPost(`/api/settings/${path}`, { on: input.checked });
    _showExperiment(x, s);
    x.done?.(s);
  } catch (e) {
    toast(e instanceof TypeError ? 'Could not save the setting' : e.message, 'error');  // TypeError: no answer at all
    input.checked = !input.checked;
  }
}

const _CHECK_LABELS = { 0: 'Off: at the hourly scan', 1: 'Every minute', 5: 'Every 5 minutes', 15: 'Every 15 minutes', 60: 'Every hour' };

/** How often new music is looked for between scans (server/scanner.py check_minutes). */
async function setScanCheck(select) {
  try {
    await apiPost('/api/settings/scan_check', { minutes: Number(select.value) });
    for (const o of select.options) o.defaultSelected = o.selected;
    toast(Number(select.value) ? `New music is looked for ${_CHECK_LABELS[select.value].toLowerCase()}` : 'New music is found at the hourly scan');
  } catch (e) {
    toast('Could not save the setting', 'error');
    for (const o of select.options) o.selected = o.defaultSelected;  // the one that is kept
  }
}

/** Music that the last scan did not read, by kind, the most first: "212 music files were left out: 200 M4A, 12 OGG."; "" when there is none.
 *  Of more than four kinds the first three, then the files of the others. */
function leftOutText(scan) {
  const kinds = Object.entries(scan?.changes?.left_out || {}).sort((a, b) => b[1] - a[1]);
  if (!kinds.length) return '';
  const sum = list => list.reduce((n, [, files]) => n + files, 0);
  const total = sum(kinds);
  if (total === 1) return `1 music file was left out (${kinds[0][0]}).`;
  const named = kinds.length > 4 ? kinds.slice(0, 3) : kinds;
  const others = sum(kinds.slice(named.length));
  return `${total.toLocaleString()} music files were left out: ${named.map(([kind, files]) => `${files.toLocaleString()} ${kind}`).join(', ')}`
    + `${others ? ` and ${others.toLocaleString()} other${others === 1 ? '' : 's'}` : ''}.`;
}

function _renderScanSummary(scan) {
  const check = document.getElementById('scan-check');
  if (check && scan.check_min !== undefined && document.activeElement !== check) {
    check.innerHTML = Object.entries(_CHECK_LABELS).map(([v, label]) => `<option value="${v}" ${Number(v) === scan.check_min ? 'selected' : ''}>${label}</option>`).join('');
  }
  const arriving = scan.arriving?.folders || 0;
  document.getElementById('scan-arriving').textContent = arriving
    ? `New music arriving in ${arriving} folder${arriving === 1 ? '' : 's'}: each track is added once its copy is done.`
    : '';
  const el = document.getElementById('settings-scan'), left = document.getElementById('settings-left-out');
  left.textContent = scan.running ? '' : leftOutText(scan);
  left.classList.toggle('hidden', !left.textContent);
  if (scan.running) {
    el.textContent = ScanSays.goes(scan);
  } else if (scan.finished_at) {
    const c = scan.changes || {};
    el.textContent = `Last scan ${new Date(scan.finished_at * 1000).toLocaleString()}: ${_count(c.files ?? '?', 'file')}, ${_count(c.albums ?? '?', 'album')}` +
      (scan.error ? `. ${scan.error}` : '.');
  } else {
    el.textContent = '';
  }
}

// ── re-sync progress ─────────────────────────────────────

let _syncWasRunning = false;

function _syncStep(label, state, detail) {
  const running = state && state.running;
  const total = state?.total || 0;
  const done = state?.done || 0;
  const pct = running ? (total ? Math.round((done / total) * 100) : 0) : (total || done ? 100 : 0);
  const icon = running
    ? '<span class="inline-block w-3 h-3 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></span>'
    : (total || done) ? '<i class="bi bi-check2 text-green"></i>' : '<i class="bi bi-dot text-outline-v"></i>';
  return `
    <div class="sync-step ${running ? 'running' : ''}">
      <div class="flex items-center gap-2 text-sm">
        <span class="w-4 flex justify-center">${icon}</span>
        <span class="text-on-surface">${label}</span>
        <span class="ml-auto text-xs text-outline tabular-nums">${esc(detail)}</span>
      </div>
      <div class="sync-bar mt-1.5 ml-6"><div style="width:${pct}%"></div></div>
    </div>`;
}

function renderSyncProgress(s) {
  const box = document.getElementById('settings-sync');
  if (!box) return;
  const running = syncRunning(s);
  const btn = document.getElementById('settings-rescan');
  if (btn) btn.disabled = running;
  if (!running && !_syncWasRunning) {
    box.classList.add('hidden');
    return;
  }
  const scan = s.scan || {}, info = s.album_info || {}, cov = s.covers || {}, boxes = s.box_sets || {};
  const count = (st) => st.total ? `${(st.done || 0).toLocaleString()} / ${st.total.toLocaleString()}` : '';
  const scanDetail = scan.running ? `${scan.phase}${scan.total ? ` · ${count(scan)}` : '…'}` : 'done';
  const boxDetail = boxes.running ? `${count(boxes)} · ${boxes.found || 0} found` : boxes.total ? `${boxes.found || 0} found`
    : (scan.running ? 'waiting' : 'nothing new');
  const infoDetail = info.running ? count(info) : info.total ? `${info.found || 0} found` : (scan.running ? 'waiting' : 'nothing new');
  const covDetail = cov.running ? `${count(cov)} · ${cov.found || 0} found` : cov.total ? `${cov.found || 0} of ${cov.total} found`
    : (scan.running || info.running ? 'waiting' : 'nothing missing');
  box.innerHTML = `
    <p class="font-label text-2xs uppercase tracking-[0.12em] font-bold ${running ? 'text-primary' : 'text-green'}">
      ${running ? 'Re-sync in progress' : 'Re-sync finished'}</p>
    ${_syncStep('Music files', scan.running ? scan : { done: 1 }, scanDetail)}
    ${_syncStep('Box sets and multi-CD releases (MusicBrainz)', boxes.running || boxes.total ? boxes : null, boxDetail)}
    ${_syncStep('Album info (MusicBrainz, Wikipedia)', info.running || info.total ? info : null, infoDetail)}
    ${_syncStep('Missing covers (Apple, MusicBrainz, Deezer)', cov.running || cov.total ? cov : null, covDetail)}`;
  box.classList.remove('hidden');
  if (_syncWasRunning && !running) _renderScanSummary(scan);  // the summary line shows the new totals
  _syncWasRunning = running;
}

async function _folderCommand(op, body) {
  try {
    const r = await fetch(`/api/libraries/${op}`, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(body) });
    const s = await r.json();
    if (!r.ok) throw Object.assign(new Error(s.error || 'Could not change the folders'), { said: true });
  } catch (e) {
    toast(e.said ? e.message : failureText(e), 'error');
    return false;
  }
  renderSettings();
  setTimeout(pollStatus, 500);
  return true;
}

function addFolderKey(e) { if (e.key === 'Enter') addFolder(); }

async function addFolder() {
  const input = document.getElementById('folder-input');
  const path = input.value.trim();
  if (!path) return;
  if (await _folderCommand('add', { path })) {
    toast('Folder added, scanning it now', 'success');
    input.value = '';
    document.getElementById('folder-browser').classList.add('hidden');
  }
}

async function removeFolder(name, btn) {
  if (!confirm('Stop scanning this folder? Its albums leave the library at the next scan. Your tags, likes and plays are kept.')) return;
  btn.disabled = true;
  if (await _folderCommand('remove', { name })) toast('Folder removed, rescanning');
  else btn.disabled = false;
}

async function browseFolders(path) {
  const box = document.getElementById('folder-browser');
  box.classList.remove('hidden');
  let r;
  try {
    const res = await fetch(`/api/fs?path=${encodeURIComponent(path || document.getElementById('folder-input').value || '')}`, { headers: waxHeaders() });
    r = await res.json();
    if (!res.ok) throw new Error(r.error);
  } catch (e) {
    box.innerHTML = `<p class="text-sm text-danger px-2 py-2">${esc(e.message || 'Cannot open this folder')}</p>`;
    return;
  }
  _browsePath = r.path;
  document.getElementById('folder-input').value = r.path;
  const row = (icon, label, path) => `<button class="queue-row w-full text-left" data-path="${esc(path)}" data-on-click="browseFolders(this.dataset.path)">
      <i class="bi ${icon} text-outline text-lg"></i><span class="text-sm text-on-surface truncate">${esc(label)}</span><span></span></button>`;
  box.innerHTML = `
    <div class="flex items-center justify-between gap-2 px-2 pb-2">
      <span class="font-mono text-xs text-outline break-all">${esc(r.path)}</span>
      <button class="btn-primary-new shrink-0" data-on-click="addFolder()"><i class="bi bi-check2"></i> Use this folder</button>
    </div>
    <div class="max-h-72 overflow-y-auto">
      ${r.parent ? row('bi-arrow-90deg-up', '..', r.parent) : ''}
      ${r.folders.map(f => row('bi-folder', f, `${r.path.replace(/\/$/, '')}/${f}`)).join('') || '<p class="text-xs text-outline px-2">No sub-folders.</p>'}
    </div>`;
}

// ── duplicate albums: errors (one folder) and warnings (several folders) ──
// Fixing a copy (one by one, or several selected) moves its files to a trash folder after two confirmations: the files,
// then a typed word (the album title, or REMOVE <n>). From the LAN only, with the music folder writable. Emptying the
// trash is confirmed twice too (server/trash.py).

let _duplicates = null;
let _trash = null;          // GET /api/library/trash: writable, local, trash size
const _keepChoice = {};     // group key -> album id the owner chose to keep instead of the suggested one
const _selected = new Set();  // keys of the warning groups selected for "Fix selected"

/** A group's key: its albums' ids (stable when the list is fetched again; a group that changed is a new group). */
function _gkey(g) {
  return g.albums.map(a => a.id).sort((x, y) => x - y).join('-');
}

async function renderDuplicates() {
  const summary = document.getElementById('duplicates-summary');
  const button = document.getElementById('duplicates-review');
  try {
    _duplicates = await apiGet('/api/library/duplicates');
  } catch (e) {
    summary.textContent = 'Duplicate albums: could not check.';
    button.classList.add('hidden');
    return;
  }
  const { errors, warnings } = _duplicates;
  const parts = [];
  if (errors) parts.push(`<span class="text-danger">${errors} error${errors > 1 ? 's' : ''}</span>`);
  if (warnings) parts.push(`<span class="text-amber">${warnings} warning${warnings > 1 ? 's' : ''}</span>`);
  summary.innerHTML = parts.length ? `Duplicate albums: ${parts.join(', ')}` : 'No duplicate albums.';
  SettingsNav.tidy({ errors, warnings });
  button.classList.toggle('hidden', !parts.length);
  renderTrash();
}

/** The albums a scan recognised in another folder (server/moved.py): the row is there when there are any. */
async function renderMoved() {
  let albums = [];
  try {
    albums = (await apiGet('/api/library/moved')).albums;
  } catch (e) { /* only told, nothing to do: the row stays away */ }
  document.getElementById('settings-moved').classList.toggle('hidden', !albums.length);
  document.getElementById('moved-list').innerHTML = albums.map(a => `
    <li class="text-xs text-outline">
      ${a.album_id ? `<a class="text-on-surface-v hover:text-primary" href="#album/${a.album_id}">${esc(a.title)}</a>` : `<span class="text-on-surface-v">${esc(a.title)}</span>`}
      · ${esc(a.artist)} · ${_shortDate(a.moved_at)}
      <span class="block break-words">${esc(a.from_folder || '/')} <i class="bi bi-arrow-right" aria-label="to"></i> ${esc(a.to_folder || '/')}</span>
    </li>`).join('');
}

function _canRemove() {
  return !!(_trash && _trash.writable && _trash.local);
}

async function renderTrash() {
  try {
    _trash = await apiGet('/api/library/trash');
  } catch (e) {
    _trash = null;
  }
  const help = document.getElementById('removal-help');
  if (!help) return;
  const t = _trash || { writable: false, local: true, trash_files: 0, trash_size: 0 };
  help.textContent = _removalHelp(t);
  document.getElementById('settings-removal').classList.toggle('hidden', !t.trash_files);  // the Careful box: only with something to empty
  SettingsNav.tidy({ trash: t.trash_files });
  document.getElementById('trash-usage').textContent = `Trash: ${t.trash_files} file${t.trash_files === 1 ? '' : 's'}, ${fmtSize(t.trash_size)}. Restore them by hand, or empty it.`;
  Locked.set(document.getElementById('trash-empty'), _canRemove() ? '' : !t.local ? 'You can do this only on your local network.' : 'Wax Player can only read the music folder. To empty the trash, give it write access.');
}

function _removalHelp(t) {
  return !t.local
    ? 'Files can only be removed from your local network, not through a remote connection.'
    : !t.writable
      ? 'The music folder is read-only for Wax Player: in Docker, mount it without ":ro" to remove files. Nothing else is ever changed.'
      : 'Duplicates are fixed from Review…: a copy you fix goes to a .wax-trash folder at the top of its music folder, after two confirmations. Your likes, tags and plays go to the copy you keep.';
}

async function _filesPost(path, body, more = {}) {
  const r = await fetch(path, { ...more, method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(body) });
  const data = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(data.error || `error ${r.status}`);
  return data;
}

function _keepOf(g) {
  const chosen = _keepChoice[_gkey(g)];
  if (chosen && g.albums.some(a => a.id === chosen)) return chosen;
  return (g.albums.find(a => a.keep) || g.albums[0]).id;
}

function _duplicateGroupHtml(g) {
  const gi = _gkey(g);
  const error = g.level === 'error';
  const keepId = _keepOf(g);
  const fixable = !error || g.kind === 'copies';  // a split album or a disc set is fixed by retagging, never by moving files
  const head = error
    ? `<span class="text-danger"><i class="bi bi-x-octagon"></i> Same folder</span> · ${esc(_ERROR_KINDS[g.kind] || _ERROR_KINDS.split)}`
    : `<span class="text-amber"><i class="bi bi-exclamation-triangle"></i> ${g.albums.length} folders</span>${g.same_files ? ' · same files' : ''}`;
  const rows = g.albums.map(a => {
    const keep = !error && a.id === keepId;
    const other = error ? (g.albums.find(b => b.id !== a.id) || {}).id : keepId;
    const actions = keep
      ? '<span class="shrink-0 text-xs font-semibold text-primary"><i class="bi bi-check2-circle"></i> Keep</span>'
      : `${error ? '' : `<button class="shrink-0 text-xs text-outline hover:text-primary" data-g="${gi}" data-id="${a.id}" data-on-click="keepInstead(this)">Keep this one</button>`}
         ${_canRemove() && fixable
           ? `<button class="shrink-0 btn-ghost-new btn-danger text-xs" data-id="${a.id}" data-keep="${other}" data-on-click="startRemove(this)"><i class="bi bi-trash3"></i> Fix…</button>`
           : `<button class="shrink-0 detail-overlay-btn" data-path="${esc(a.folder)}" data-on-click="copyDuplicatePath(this.dataset.path)"
                title="Copy the folder path" aria-label="Copy the folder path"><i class="bi bi-clipboard text-sm"></i></button>`}`;
    return `
    <div class="flex flex-wrap sm:flex-nowrap items-center gap-3 rounded-lg px-3 py-2 ${keep ? 'bg-surface-high' : ''}">
      <button class="shrink-0 w-12 h-12 rounded overflow-hidden bg-surface-high" data-id="${a.id}" data-on-click="openDuplicateAlbum(this.dataset.id)" aria-label="Open the album">
        ${a.art_hash ? `<img src="${artUrl(a, 300)}" alt="" class="w-full h-full object-cover" loading="lazy">` : '<i class="bi bi-disc text-outline"></i>'}
      </button>
      <div class="flex-1 min-w-0">
        <p class="text-sm text-on-surface truncate"><button class="hover:text-primary text-left" data-id="${a.id}" data-on-click="openDuplicateAlbum(this.dataset.id)">${esc(a.title)}</button>
          <span class="text-outline">· ${esc(a.artist)}</span></p>
        <p class="text-xs text-outline">${esc(a.format || '?')} · ${a.track_count} track${a.track_count === 1 ? '' : 's'} · ${fmtDuration(a.duration)}${error || keep ? '' : ' · <span class="text-amber">can remove</span>'}</p>
        <p class="font-mono text-xs text-outline break-all select-all">${esc(a.folder)}</p>
      </div>
      <div class="flex items-center gap-3 ml-auto">${actions}</div>
    </div>`;
  }).join('');
  const pick = !error && _canRemove()
    ? `<input type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0 mr-2 align-[-2px]" data-g="${gi}"
         ${_selected.has(gi) ? 'checked' : ''} data-on-change="selectDuplicate(this)" aria-label="Select to fix">`
    : '';
  return `
    <div class="bg-surface-low rounded-lg p-3 ${_selected.has(gi) ? 'ring-1 ring-primary/50' : ''}">
      <p class="text-sm text-on-surface font-semibold px-1">${pick}${esc(g.title)} <span class="font-normal text-outline">· ${esc(g.artist)}</span></p>
      <p class="text-xs text-outline px-1 mb-2">${head}</p>
      ${error ? _errorExplainHtml(g) : _warningExplainHtml(g)}
      <div class="space-y-1">${rows}</div>
    </div>`;
}

const _ERROR_KINDS = {
  copies: 'it holds the same tracks twice',
  split: 'one album whose tags disagree',
};

function _shown(v) {
  return v === '' || v === null || v === undefined ? '<i>empty</i>' : `<b class="font-semibold text-on-surface">${esc(String(v))}</b>`;
}

/** Why one folder holds two albums of the same title: the tags that differ, which tracks have them, and what to do. */
function _errorExplainHtml(g) {
  const tracks = g.tracks || {};
  const label = id => {
    const t = tracks[id] || { count: 0, numbers: '' };
    const sub = (t.subfolders || []).length ? ` in ${t.subfolders.map(esc).join(', ')}` : '';
    return `${t.count} track${t.count === 1 ? '' : 's'}${t.numbers ? ` (${esc(t.numbers)})` : ''}${sub}`;
  };
  const diffs = (g.differences || []).map(d => `
    <li><span class="text-outline">${esc(d.label)}:</span> ${d.values.map(v => `${_shown(v.value)} <span class="text-outline">on ${label(v.album_id)}</span>`).join(' <span class="text-outline">vs</span> ')}</li>`).join('');
  let advice;
  if (g.kind === 'copies') {
    advice = 'The same tracks are here twice: fix one of the two albums to move its files to the trash.';
  } else {
    const ids = g.albums.map(a => a.id);
    const count = id => (tracks[id] || {}).count || 0;
    const fewer = ids.reduce((x, y) => count(y) < count(x) ? y : x, ids[0]);
    // per tag, the value to give every track: the one on the most tracks, an empty one only when nothing else is there
    const target = (g.differences || []).map(d => {
      const best = [...d.values].sort((x, y) => (x.value === '' || x.value === null) - (y.value === '' || y.value === null) || count(y.album_id) - count(x.album_id))[0];
      return `${esc(d.label.toLowerCase())} ${_shown(best.value)}`;
    }).join(' and ');
    const files = ((tracks[fewer] || {}).files || []).map(esc).join(', ');
    advice = `Nothing to remove: give every track ${target || 'the same album tags'}, then rescan.${files ? ` The ones that differ now: ${files}.` : ''}`;
  }
  return `
    <div class="mx-1 mb-2 rounded-md bg-surface px-3 py-2 text-xs text-outline space-y-1">
      ${diffs ? `<ul class="space-y-0.5">${diffs}</ul>` : ''}
      <p class="${g.kind === 'copies' ? '' : 'text-primary-dim'}"><i class="bi bi-lightbulb"></i> ${advice}</p>
    </div>`;
}

/** Why copies in several folders are one album, and how they differ. */
function _warningExplainHtml(g) {
  const parts = [];
  const names = new Set(g.albums.map(a => `${a.artist}\u0000${a.title}`));
  if (names.size > 1) parts.push(`same album and main artist, written differently: ${g.albums.map(a => `${esc(a.artist)} – ${esc(a.title)}`).filter((v, i, arr) => arr.indexOf(v) === i).join(' / ')}`);
  if (g.same_files) {
    parts.push('the same files in every folder: identical copies');
  } else {
    const differs = (key, show) => {
      const vals = g.albums.map(a => show(a));
      return new Set(vals).size > 1 ? vals.join(' / ') : '';
    };
    const fmt = differs('format', a => a.format || '?');
    const n = differs('tracks', a => `${a.track_count} tracks`);
    const len = differs('length', a => fmtDuration(a.duration));
    const year = differs('year', a => a.year || '?');
    if (fmt) parts.push(`format ${esc(fmt)}`);
    if (n) parts.push(esc(n));
    else if (len) parts.push(`length ${esc(len)}`);
    if (year) parts.push(`year ${esc(year)}`);
  }
  if (!parts.length) return '';
  return `<p class="mx-1 mb-2 text-xs text-outline"><i class="bi bi-info-circle"></i> ${parts.join(' · ')}</p>`;
}

function _selectedItems() {
  const groups = (_duplicates && _duplicates.groups) || [];
  const items = [];
  for (const g of groups) {
    if (g.level === 'error' || !_selected.has(_gkey(g))) continue;
    const keepId = _keepOf(g);
    for (const a of g.albums) if (a.id !== keepId) items.push({ album_id: a.id, keep_id: keepId });
  }
  return items;
}

function _renderDuplicateBar() {
  const bar = document.getElementById('duplicates-bar');
  const groups = (_duplicates && _duplicates.groups) || [];
  if (!groups.length) { bar.innerHTML = ''; return; }
  if (!_canRemove()) {
    bar.innerHTML = `<p class="text-xs text-amber bg-surface-low rounded-md px-3 py-2"><i class="bi bi-info-circle"></i> ${esc(_removalHelp(_trash || { local: true, writable: false }))}</p>`;
    return;
  }
  const n = _selectedItems().length;
  bar.innerHTML = `
    <div class="flex flex-wrap items-center gap-2">
      <button class="btn-ghost-new text-xs" data-on-click="selectDuplicates('warnings')">Select all</button>
      <button class="btn-ghost-new text-xs" data-on-click="selectDuplicates('same')" title="Copies made of the same files: the safest to fix">Select the same files</button>
      ${_selected.size ? '<button class="btn-ghost-new text-xs" data-on-click="selectDuplicates(\'none\')">Clear</button>' : ''}
      <span class="flex-1"></span>
      <button id="fix-selected" class="btn-ghost-new btn-danger text-xs" ${Locked.html(!n && 'Select something to fix.')} data-on-click="startFixSelected()">
        <i class="bi bi-trash3"></i> Fix selected${n ? ` (${n})` : ''}…</button>
    </div>`;
}

function selectDuplicate(box) {
  if (box.checked) _selected.add(box.dataset.g); else _selected.delete(box.dataset.g);
  _renderDuplicateList();
}

function selectDuplicates(which) {
  _selected.clear();
  for (const g of ((_duplicates && _duplicates.groups) || [])) {
    if (g.level !== 'error' && (which === 'warnings' || (which === 'same' && g.same_files))) _selected.add(_gkey(g));
  }
  _renderDuplicateList();
}

function _renderDuplicateList() {
  _renderDuplicateBar();
  const body = document.getElementById('duplicates-body');
  const groups = (_duplicates && _duplicates.groups) || [];
  body.innerHTML = groups.length
    ? `<p class="text-xs text-outline">The copy to keep is the best one: lossless first, then the higher resolution, the most tracks, cover art.</p>` +
      groups.map(g => _duplicateGroupHtml(g)).join('')
    : '<p class="text-sm text-outline">No duplicate albums.</p>';
}

async function openDuplicates() {
  if (!_duplicates) await renderDuplicates();
  if (!_trash) await renderTrash();
  _renderDuplicateList();
  AppModal.show('duplicates-modal');
}

function keepInstead(btn) {
  _keepChoice[btn.dataset.g] = Number(btn.dataset.id);
  _renderDuplicateList();
}

function openDuplicateAlbum(id) {
  AppModal.hide('duplicates-modal');
  showAlbum(Number(id));
}

async function copyDuplicatePath(path) {
  if (await copyText(path)) toast('Folder path copied');
  else toast('Select the path to copy it', 'error');
}

// ── the two confirmations ──

/** A title as it is compared with what somebody typed: curly quotes are straight ones, as in `_plain` of server/trash.py. */
const _plainTitle = v => v.trim().replace(/[\u2018\u2019\u02bc]/g, "'").replace(/[\u201c\u201d]/g, '"').toLowerCase();

function _confirmStep2(expected, label, run, exact = false, icon = 'bi-trash3') {
  const body = document.getElementById('remove-body');
  body.insertAdjacentHTML('beforeend', `
    <div id="remove-step2" class="space-y-2 pt-2 border-t border-outline-v/30">
      <p>To confirm, type <span class="font-mono text-danger">${esc(expected)}</span></p>
      <input id="remove-typed" type="text" autocomplete="off" spellcheck="false"
             class="w-full bg-surface-low border border-outline-v/40 rounded-md text-sm text-on-surface py-2 px-3">
      <div class="flex justify-end gap-2 pt-1">
        <button class="btn-ghost-new" data-dismiss="modal">Cancel</button>
        <button id="remove-go" class="btn-danger-solid"><i class="bi ${icon}"></i> ${esc(label)}</button>
      </div>
    </div>`);
  const input = document.getElementById('remove-typed');
  const go = document.getElementById('remove-go');
  const same = v => exact ? v.trim() === expected : _plainTitle(v) === _plainTitle(expected);
  const ready = () => Locked.set(go, same(input.value) ? '' : `Type ${expected} above first.`);
  ready();
  input.addEventListener('input', ready);
  go.addEventListener('click', async () => {
    if (!same(input.value)) return;
    go.disabled = true;
    input.disabled = true;
    await run(input.value);
  });
  input.focus();
}

async function startRemove(btn) {
  const albumId = Number(btn.dataset.id), keepId = Number(btn.dataset.keep);
  let plan;
  try {
    plan = await _filesPost('/api/library/remove/plan', { album_id: albumId, keep_id: keepId });
  } catch (e) {
    toast(String(e.message), 'error');
    return;
  }
  const files = [...plan.files, ...plan.extra_files];
  document.getElementById('remove-title').textContent = 'Remove this copy?';
  document.getElementById('remove-body').innerHTML = `
    <p><b>${esc(plan.album.title)}</b> <span class="text-outline">· ${esc(plan.album.artist)}</span></p>
    <p class="text-xs text-outline">${plan.whole_folder ? 'The whole folder' : 'These files (the folder keeps everything else)'}:
      <span class="font-mono break-all">${esc(plan.album.folder)}</span></p>
    <ul class="max-h-40 overflow-y-auto bg-surface-low rounded-md px-3 py-2 font-mono text-xs text-outline space-y-0.5">
      ${files.map(f => `<li class="break-all">${esc(f)}</li>`).join('')}
    </ul>
    <p>${files.length} file${files.length === 1 ? '' : 's'}, ${fmtSize(plan.size)}, go to the trash folder <span class="font-mono">.wax-trash</span>.
      You can restore them by hand until you empty the trash.</p>
    <p class="text-xs text-outline"><i class="bi bi-check2-circle text-primary"></i> Kept: <span class="font-mono break-all">${esc(plan.keep.folder)}</span>.
      Likes, tags and plays move to it.</p>
    <div id="remove-step1" class="flex justify-end gap-2">
      <button class="btn-ghost-new" data-dismiss="modal">Cancel</button>
      <button id="remove-next" class="btn-ghost-new btn-danger">Continue…</button>
    </div>`;
  AppModal.show('remove-modal');
  document.getElementById('remove-next').addEventListener('click', () => {
    document.getElementById('remove-step1').remove();
    _confirmStep2(plan.album.title, 'Move to trash', async typed => {
      try {
        const r = await _filesPost('/api/library/remove', { album_id: albumId, keep_id: keepId, confirm: typed });
        toast(`${r.moved} file${r.moved === 1 ? '' : 's'} moved to the trash`, 'success');
        AppModal.hide('remove-modal');
        for (const g of (_duplicates.groups || [])) g.albums = g.albums.filter(a => a.id !== albumId);
        _duplicates.groups = _duplicates.groups.filter(g => g.albums.length > 1);
        _renderDuplicateList();
        renderTrash();
        setTimeout(_refreshAfterRescan, 4000);
      } catch (e) {
        toast(String(e.message), 'error');
        AppModal.hide('remove-modal');
      }
    });
  });
}

function openEmptyTrash() {
  const t = _trash || { trash_files: 0, trash_size: 0, folders: [] };
  document.getElementById('remove-title').textContent = 'Empty the trash?';
  document.getElementById('remove-body').innerHTML = `
    <p><b>${t.trash_files} file${t.trash_files === 1 ? '' : 's'}, ${fmtSize(t.trash_size)}</b> will be deleted for good.</p>
    <p class="text-danger"><i class="bi bi-exclamation-octagon"></i> This cannot be undone: they will not be in any recycle bin.</p>
    <p class="text-xs text-outline">${(t.folders || []).filter(f => f.trash_files).map(f => `<span class="font-mono">${esc(f.display)}/.wax-trash</span>`).join(', ')}</p>
    <div id="remove-step1" class="flex justify-end gap-2">
      <button class="btn-ghost-new" data-dismiss="modal">Cancel</button>
      <button id="remove-next" class="btn-ghost-new btn-danger">Continue…</button>
    </div>`;
  AppModal.show('remove-modal');
  document.getElementById('remove-next').addEventListener('click', () => {
    document.getElementById('remove-step1').remove();
    _confirmStep2('DELETE', 'Delete for good', async typed => {
      try {
        const r = await _filesPost('/api/library/trash/empty', { confirm: typed });
        toast(`${r.deleted_files} file${r.deleted_files === 1 ? '' : 's'} deleted`, 'success');
      } catch (e) {
        toast(String(e.message), 'error');
      }
      AppModal.hide('remove-modal');
      renderTrash();
    }, true);
  });
}

async function startFixSelected() {
  const items = _selectedItems();
  if (!items.length) return;
  let plan;
  try {
    plan = await _filesPost('/api/library/remove/batch/plan', { items });
  } catch (e) {
    toast(String(e.message), 'error');
    return;
  }
  document.getElementById('remove-title').textContent = `Fix ${plan.count} duplicate${plan.count === 1 ? '' : 's'}?`;
  document.getElementById('remove-body').innerHTML = `
    <ul class="max-h-64 overflow-y-auto bg-surface-low rounded-md px-3 py-2 text-xs space-y-2">
      ${plan.items.map(p => `
        <li>
          <p class="text-on-surface"><b>${esc(p.album.title)}</b> <span class="text-outline">· ${esc(p.album.artist)} · ${p.files.length + p.extra_files.length} files${p.whole_folder ? ', whole folder' : ''}</span></p>
          <p class="font-mono text-danger/90 break-all"><i class="bi bi-trash3"></i> ${esc(p.album.folder)}</p>
          <p class="font-mono text-outline break-all"><i class="bi bi-check2-circle text-primary"></i> ${esc(p.keep.folder)}</p>
        </li>`).join('')}
    </ul>
    <p><b>${plan.count} cop${plan.count === 1 ? 'y' : 'ies'}, ${plan.files} files, ${fmtSize(plan.size)}</b> go to the trash folder <span class="font-mono">.wax-trash</span>.
      The copies marked <i class="bi bi-check2-circle text-primary"></i> stay; likes, tags and plays move to them. You can restore the files by hand until you empty the trash.</p>
    <div id="remove-step1" class="flex justify-end gap-2">
      <button class="btn-ghost-new" data-dismiss="modal">Cancel</button>
      <button id="remove-next" class="btn-ghost-new btn-danger">Continue…</button>
    </div>`;
  AppModal.show('remove-modal');
  document.getElementById('remove-next').addEventListener('click', () => {
    document.getElementById('remove-step1').remove();
    _confirmStep2(plan.confirm, 'Move to trash', async typed => {
      let done = [];  // the copies moved: only those leave the list now (the rescan tells the rest)
      try {
        const r = await _filesPost('/api/library/remove/batch', { items, confirm: typed });
        done = r.done.map(d => d.id);
        toast(`${r.done.length} duplicate${r.done.length === 1 ? '' : 's'} fixed: ${r.moved} files moved to the trash`, 'success');
      } catch (e) {
        toast(String(e.message), 'error');
      }
      AppModal.hide('remove-modal');
      for (const k of Object.keys(_keepChoice)) delete _keepChoice[k];
      _selected.clear();
      _duplicates = null;
      await renderDuplicates();  // what is left (the copies moved are gone from the list at once)
      const gone = new Set(done);
      if (_duplicates) {
        for (const g of _duplicates.groups) g.albums = g.albums.filter(a => !gone.has(a.id));
        _duplicates.groups = _duplicates.groups.filter(g => g.albums.length > 1);
      }
      _renderDuplicateList();
      setTimeout(_refreshAfterRescan, 4000);
    }, true);
  });
}

/** After the rescan that follows a fix: the counts, and the open list (selections and choices are kept by group). */
async function _refreshAfterRescan() {
  await renderDuplicates();
  if (document.getElementById('duplicates-modal').classList.contains('active')) _renderDuplicateList();
}

// ─────────────────────────────────────────────────────────────────
//  SETTINGS NAVIGATION: the list of categories, a page each (#settings/<page>), the summaries, "Find a setting"
//  (docs/history/settings-rework.md). On a phone the list, then a page (#view-settings.settings-open); on a desktop the list beside the page.
// ─────────────────────────────────────────────────────────────────

const _count = (n, word) => `${n.toLocaleString()} ${word}${n === 1 ? '' : 's'}`;

const SettingsNav = (() => {
  const PAGES = { devices: 'Devices', profiles: 'Profiles', appearance: 'Appearance', folders: 'Folders and scans', tidy: 'Tidy up', labels: 'Hidden labels',
    history: 'Listening history', backup: 'Backup', services: 'Services', outside: 'Wax Everywhere', experimental: 'Experimental', updates: 'Updates' };
  const WORDS = { outside: 'outside listen away from home' };  // other words for a whole page: one that has a name says what it is about
  const ICONS = { devices: 'bi-speaker', profiles: 'bi-people', appearance: 'bi-palette', folders: 'bi-folder2-open', tidy: 'bi-stars', labels: 'bi-eye-slash',
    history: 'bi-clock-history', backup: 'bi-cloud-arrow-up', services: 'bi-plug', outside: 'bi-door-open', experimental: 'bi-flask', updates: 'bi-arrow-repeat' };
  // one entry per setting: its name, its page, what to show ("device:<part>" is a part of the first device), other words for it
  const INDEX = [
    ['Queue: one per device or one for all', 'devices', '#settings-queue', 'automatic spotify zones shared'],
    ['Max volume', 'devices', 'device:max', 'volume loud louder limit'],
    ['Sleep when idle', 'devices', 'device:idle', 'standby power off auto power down sleep timer'],
    ['Volume levelling between albums', 'devices', 'device:levelling', 'leveling loudness replaygain gain normalize'],
    ['Test this device', 'devices', 'device:test', 'check certify certified compatible works beeps formats gapless'],
    ['Send a device report', 'devices', 'device:test', 'github certify certified certification share result'],
    ['Meter timing', 'devices', 'device:meters', 'meters vu needles delay late early sync'],
    ['Calibrate the meters', 'devices', 'device:meters', 'calibration tap click needles timing'],
    ['Meter sensitivity', 'devices', 'device:meters', 'meters vu needles offset percent high low calm'],
    ['Rated power of the amplifier', 'devices', 'device:meters', 'watts blue amber silver meters'],
    ['Meters and the volume', 'devices', 'device:meters', 'follow volume full scale level needles'],
    ['Profiles: who listens', 'profiles', '#settings-profiles', 'people person user account family name colour color likes history order sort move'],
    ['Admin PIN', 'profiles', '#settings-pin', 'lock password code children kids protect admins'],
    ['Add a profile', 'profiles', '#profile-add', 'new person user people family'],
    ["The cover's colour in the player", 'appearance', '#settings-cover-colors', 'colour color cover art tint background player now playing off slight more'],
    ['Theme', 'appearance', '#settings-theme', 'colours colors look dark light blue glow silver black hifi graphite pixel fonts'],
    ['Meters: dark or light', 'appearance', '#settings-meter-look', 'vu needles meter face black white graphite'],
    ['Text size', 'appearance', '#settings-text-size', 'font bigger smaller zoom large'],
    ['Music folders', 'folders', '#settings-folders', 'library path share nas remove'],
    ['Add a folder', 'folders', '#settings-add-folder', 'browse mount docker volume path'],
    ['Rescan now', 'folders', '#settings-rescan-row', 'scan sync refresh update last'],
    ['Look for new music', 'folders', '#settings-scan-check', 'watch arriving minutes nas disks sleep'],
    ['Discs to group', 'tidy', '#settings-sets', 'sets multi-disc cd box group'],
    ['Duplicate albums', 'tidy', '#settings-duplicates', 'copies errors warnings fix remove'],
    ['Moved folders', 'tidy', '#settings-moved', 'renamed album likes tags plays lost recognised'],
    ['Empty the trash', 'tidy', '#settings-removal', 'trash delete files wax-trash'],
    ['Hidden labels', 'labels', '#settings-hidden-labels', 'record label hide hidden show again list'],
    ['History size limit', 'history', '#settings-history', 'listens keep size mb remove oldest'],
    ['Back up now', 'backup', '#backup-now-row', 'zip save export'],
    ['Local backups folder', 'backup', '#backup-local', 'daily time keep folder library cache'],
    ['Google Drive backups', 'backup', '#backup-drive', 'cloud upload api client token'],
    ['Restore a backup', 'backup', '#backup-restore', 'undo zip download'],
    ['Discogs token', 'services', '#discogs-settings', 'covers links secret account discogs'],
    ['Open to the outside', 'outside', '#outside-switch', 'remote internet away port tunnel proxy let people in close check address leads'],
    ['Who may come in from outside', 'outside', '#outside-people', 'google account address person profile sign in login'],
    ['Browsers signed in from outside', 'outside', '#outside-browsers', 'sign out sessions devices remove log out old unused inactive clean up'],
    ['Invite a device', 'outside', '#outside-invite', 'invitation code qr scan phone tablet without google account'],
    ['The address for outside, and Google', 'outside', '#outside-setup', 'sign in client id secret name domain login'],
    ['Podcasts', 'experimental', '#settings-podcasts', 'podcast episode feed rss show tab experiment'],
    ['Radio', 'experimental', '#settings-radio', 'station stream live broadcast internet radio tab experiment'],
    ['A jam with friends', 'experimental', '#settings-jam', 'party guests queue code qr share songs together turns experiment'],
    ['Lyrics', 'experimental', '#settings-lyrics', 'words song text lrc txt synchronized karaoke sing experiment'],
    ['Compressed music away from home', 'outside', '#settings-small-stream', 'data mobile smaller compress mp3 stream lossless bandwidth slow'],
    ['Release notes', 'updates', '#updates-notes', 'whats new changes past versions history news'],
    ['Server log', 'updates', '#updates-log', 'logs save download error debug'],
    ['Server memory', 'updates', '#updates-memory', 'ram usage megabytes chart graph grows restart start'],
    ['App', 'updates', '#updates-version', 'version update release about running number'],
    ['Latest release', 'updates', '#updates-latest', 'new version release notes whats new github'],
    ['Tell me about new versions', 'updates', '#updates-check', 'update notice popup card check github offline online'],
    ['Install new versions at night', 'updates', '#updates-auto', 'automatic auto update by itself hour time zero click'],
    ['Base', 'updates', '#updates-base', 'docker image python ffmpeg container project version'],
    ['Go back to the version before', 'updates', '#updates-back', 'undo update downgrade previous older roll back'],
    ['Help, or tell what does not work', '', '#settings-help', 'support bug problem question issue github contact broken report'],
    ['Update now', 'updates', '#updates-update', 'upgrade install new version nas synology docker container manager'],
  ];
  const $ = id => document.getElementById(id);
  const norm = t => t.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
  const tidyState = { sets: 0, errors: 0, warnings: 0, trash: 0 };
  const missing = new Set(['outside', 'labels']);  // pages that this server does not have, until it says so
  const _pages = () => (Admins.ok() ? Object.keys(PAGES).filter(p => !missing.has(p)) : ['appearance']);  // the pages of who is no admin (admins.js)
  let asked = '';
  let current = 'devices';  // the page shown; on a desktop, Devices when the address names none
  let hits = [];
  let active = 0;

  /** Shows a page: the one the address names; with none, the list (phone) or Devices beside it (desktop). */
  function show(page) {
    asked = page;
    const named = _pages().includes(page);
    const next = named ? page : _pages()[0];
    const changed = next !== current;
    current = next;
    $('view-settings').classList.toggle('settings-open', named);
    document.querySelectorAll('[data-settings-page]').forEach(s => s.classList.toggle('hidden', s.dataset.settingsPage !== current));
    document.querySelectorAll('[data-settings-cat]').forEach(a => {
      const on = a.dataset.settingsCat === current;
      a.classList.toggle('active', on);
      if (on) a.setAttribute('aria-current', 'page');
      else a.removeAttribute('aria-current');
    });
    PageTitle.look();
    if (changed || (named && window.innerWidth < 768)) window.scrollTo(0, 0);
  }

  /** What it shows: a page of its own, or the list. */
  const name = () => (_pages().includes(asked) ? PAGES[current] : 'Settings');

  function summary(page, text, badge = '') {
    const el = document.querySelector(`[data-settings-sum="${page}"]`);
    if (el) el.textContent = text;
    const b = document.querySelector(`[data-settings-badge="${page}"]`);
    if (b) b.innerHTML = badge;
  }

  /** Whether this server has this page (Wax Everywhere: outside.js). */
  function has(page, there) {
    if (there !== missing.has(page)) return;
    if (there) missing.delete(page);
    else missing.add(page);
    document.querySelector(`[data-settings-cat="${page}"]`).classList.toggle('hidden', !there);
    if (asked === page || current === page) show(asked);
  }

  /** What Tidy up holds, from three places (sets, duplicates, the trash): its summary and its badge. */
  function tidy(changes) {
    Object.assign(tidyState, changes);
    const t = tidyState;
    const parts = [];
    if (t.sets) parts.push(`${_count(t.sets, 'set')} to group`);
    if (t.warnings) parts.push(_count(t.warnings, 'warning'));
    if (t.trash) parts.push(`${_count(t.trash, 'file')} in the trash`);
    summary('tidy', parts.join(' · ') || (t.errors ? 'duplicate albums' : 'nothing to fix'),
      t.errors ? `<span class="settings-badge">${_count(t.errors, 'error')}</span>` : '');
  }

  function _match(query) {
    const words = norm(query).split(/\s+/).filter(Boolean);
    if (!words.length) return [];
    return INDEX.map(([name, page, target, other]) => {
      const title = norm(name), all = `${title} ${norm(page ? PAGES[page] : '')} ${WORDS[page] || ''} ${other}`;
      if (!words.every(w => all.includes(w)) || (page && !_pages().includes(page))) return null;
      if (target.startsWith('#') && document.querySelector(target)?.classList.contains('hidden')) return null;  // not there now (an empty trash)
      return { name, page, target, score: words.filter(w => title.includes(w)).length };
    }).filter(Boolean).sort((a, b) => b.score - a.score);
  }

  function _marked(name, query) {
    const words = norm(query).split(/\s+/).filter(Boolean);
    return [...name].map((c, i) => {
      const inWord = words.some(w => { const at = norm(name).indexOf(w); return at >= 0 && i >= at && i < at + w.length; });
      return inWord ? `<mark>${esc(c)}</mark>` : esc(c);
    }).join('').replace(/<\/mark><mark>/g, '');
  }

  /** "Find a setting": the list becomes the settings found, each with its page. */
  function find(query) {
    hits = _match(query);
    active = 0;
    const box = $('settings-results');
    const searching = !!query.trim();
    $('settings-find-clear').classList.toggle('hidden', !query);
    $('settings-find-key').classList.toggle('md:inline', !query);
    box.classList.toggle('hidden', !searching);
    $('settings-nav').classList.toggle('hidden', searching);
    box.innerHTML = !searching ? '' : hits.length ? hits.map((h, i) => `
      <button type="button" class="settings-hit ${i === 0 ? 'active' : ''}" role="option" data-hit="${i}" data-on-click="SettingsNav.open(${i})">
        <i class="bi ${h.page ? ICONS[h.page] : 'bi-info-circle'}"></i>
        <span class="flex-1 min-w-0"><span class="block text-sm text-on-surface">${_marked(h.name, query)}</span>
          <span class="block text-xs text-outline">${h.page ? PAGES[h.page] : 'Settings'}</span></span>
        <i class="bi bi-arrow-return-left text-outline-v"></i></button>`).join('')
      : `<p class="px-1 text-sm text-outline">No setting matches "${esc(query.trim())}".</p>`;
  }

  function clear() {
    const input = $('settings-find');
    input.value = '';
    find('');
    input.focus();
  }

  function findKey(e) {
    if (e.key === 'Escape') {
      clear();
    } else if (e.key === 'Enter' && hits.length) {
      e.preventDefault();
      open(active);
    } else if ((e.key === 'ArrowDown' || e.key === 'ArrowUp') && hits.length) {
      e.preventDefault();
      active = (active + (e.key === 'ArrowDown' ? 1 : hits.length - 1)) % hits.length;
      document.querySelectorAll('.settings-hit').forEach((b, i) => b.classList.toggle('active', i === active));
    }
  }

  /** A setting found: its page, then the setting itself, which glows for a moment. */
  function open(i) {
    if (hits[i]) _go(hits[i]);
  }

  /** A setting by its name, or a place by its address (#library), from anywhere in the app: "Show me" in the release notes. The settings
   *  are drawn after the page opens: waited for, 4 seconds at most. False when this app has no such setting. */
  function reveal(what) {
    if (/^#[a-z]+(\/[a-z]+)?$/.test(what)) {
      location.hash = what;
      return true;
    }
    const entry = INDEX.find(([name]) => name === what);
    if (!entry) return false;
    const [name, page, target] = entry;
    if (currentView === 'settings' && !NowPlaying.isOpen()) _go({ name, page, target });
    else {
      location.hash = `#settings/${page}`;
      const selector = target.startsWith('device:') ? '#settings-devices details' : target;
      const until = Date.now() + 4000;
      const look = () => {
        if (document.querySelector(selector)?.getClientRects().length) _go({ name, page, target });
        else if (Date.now() < until) setTimeout(look, 150);
      };
      setTimeout(look, 150);
    }
    return true;
  }

  function _go(h) {
    if (!h.page && $('settings-find').value) {  // it is in the list itself, which the search hides
      $('settings-find').value = '';
      find('');
    }
    if (h.page) {
      const hash = `#settings/${h.page}`;
      if (location.hash !== hash) history.pushState(null, '', hash);
      show(h.page);
    }
    let el;
    if (h.target.startsWith('device:')) {
      const device = document.querySelector('#settings-devices details');
      if (device && !device.open) device.open = true;
      el = device?.querySelector(`[data-part="${h.target.slice(7)}"]`) || device;
    } else {
      el = document.querySelector(h.target);
    }
    if (!el) return;
    requestAnimationFrame(() => {
      el.scrollIntoView({ block: 'center', behavior: 'smooth' });
      el.classList.remove('settings-glow');
      void el.offsetWidth;  // the glow again, when the same setting is found twice
      el.classList.add('settings-glow');
      setTimeout(() => el.classList.remove('settings-glow'), 1800);
    });
  }

  // "/" puts the cursor in the box (desktop), as on many sites
  document.addEventListener('keydown', e => {
    if (e.key !== '/' || currentView !== 'settings' || e.metaKey || e.ctrlKey || e.altKey) return;
    if (e.target.closest('input, textarea, select, [contenteditable]') || document.querySelector('.app-modal.active')) return;
    e.preventDefault();
    $('settings-find').focus();
  });

  /** The PIN was typed, or is asked for again: the page that was asked for, or the one there is. */
  const again = () => show(asked);

  return { show, name, again, has, summary, tidy, find, findKey, clear, open, reveal };
})();

const meterDelayMoved = input => saveSoon(input, saveMeterDelay), meterSensitivityMoved = input => saveSoon(input, saveMeterSensitivity);

Acts.add({
  _showMaxVolume, _showMeterDelay, _showMeterSensitivity, addFolder, addFolderKey, browseFolders, copyDuplicatePath, keepInstead, meterDelayMoved,
  meterSensitivityMoved, openDuplicateAlbum, openDuplicates, openEmptyTrash, removeFolder, saveIdleSleep, saveLevelling, saveMaxVolume,
  saveMeterPower, selectDuplicate, selectDuplicates, setCoverColors, setExperiment, setHistoryLimit, setMeterLook, setQueueMode, setScanCheck,
  setTextSizeSetting, setTheme, startFixSelected, startRemove, tryVolumeAgain,
});
Acts.of('SettingsNav', SettingsNav, 'clear find findKey open');
