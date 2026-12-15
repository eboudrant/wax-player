// ─────────────────────────────────────────────────────────────────
//  SETTINGS: music folders to scan (several allowed), rescan, the theme, queue per device or shared, volume limit per device
// ─────────────────────────────────────────────────────────────────

let _browsePath = '';

async function renderSettings() {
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
      <button class="btn-ghost-new" ${only ? 'disabled title="The library needs at least one folder"' : ''} data-name="${esc(f.name)}" onclick="removeFolder(this.dataset.name, this)">
        <i class="bi bi-x-lg"></i> Remove</button>
    </div>`).join('');
  _renderScanSummary(s.scan);
  renderThemeSetting();
  renderDeviceSettings();
  renderHistorySettings();
  renderDiscogsSettings();
  renderBackupSettings();
  renderDuplicates();
  AlbumSets.renderSummary();
  apiGet('/api/status').then(st => {
    document.getElementById('settings-version').textContent = `wax-player ${st.version || ''}`;
  }).catch(() => {});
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
    await apiPost('/api/history/limit', { mb });
    toast(mb ? `History kept to ${mb} MB` : 'No limit on the history', 'success');
  } catch (e) {
    toast('Could not change the limit', 'error');
  }
  renderHistorySettings();
}

// ── devices: highest volume wax-player sets ──────────────

async function renderDeviceSettings() {
  const box = document.getElementById('settings-devices');
  let r;
  try {
    r = await apiGet('/api/renderers');
  } catch (e) {
    box.innerHTML = '<p class="text-danger">Could not load the devices.</p>';
    return;
  }
  _showQueueMode(r.queue_mode);
  if (!r.renderers.length) {
    box.innerHTML = '<p class="text-sm text-outline">No device found yet.</p>';
    return;
  }
  box.innerHTML = r.renderers.map(d => `
    <div class="flex flex-wrap items-center gap-x-4 gap-y-2 bg-surface-low rounded-lg px-4 py-3">
      <i class="bi bi-speaker text-xl text-primary"></i>
      <div class="flex-1 min-w-[10rem]">
        <p class="text-sm text-on-surface">${esc(d.name)}</p>
        <p class="text-xs text-outline">${esc([d.manufacturer, d.model].filter(Boolean).join(' '))}</p>
      </div>
      <label class="flex items-center gap-3 text-xs text-outline">
        <span>Max volume</span>
        <input type="range" min="5" max="100" step="5" value="${d.max_volume}" class="np-volume w-32" style="--fill:${d.max_volume}%"
          data-udn="${esc(d.udn)}" oninput="_showMaxVolume(this)" onchange="saveMaxVolume(this)" aria-label="Max volume for ${esc(d.name)}">
        <span class="w-14 text-on-surface tabular-nums" data-max-label>${d.max_volume >= 100 ? 'No limit' : d.max_volume}</span>
      </label>
      ${_meterSettingsHtml(d)}
      ${_levellingHtml(d)}
    </div>`).join('');
}

// ── volume levelling between albums, per device (server/levelling.py) ──

function _levellingHtml(d) {
  const udn = esc(d.udn);
  return `
      <div class="w-full flex flex-wrap items-center gap-x-6 gap-y-1 pt-2 mt-1 border-t border-outline-v/20 text-xs text-outline">
        <span class="font-label uppercase tracking-[0.12em] font-bold text-primary-dim">Levelling</span>
        <label class="flex items-center gap-2" title="Each album plays at about the same loudness: the device's volume is turned up or down between albums (the files are not changed)">
          <input type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0" ${d.levelling ? 'checked' : ''}
            onchange="saveLevelling('${udn}', this.checked)">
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
  const m = d.meters || { delay_ms: 0, follow_volume: true, full_db: null, full_volume: d.max_volume };
  const udn = esc(d.udn);
  const full = typeof m.full_db !== 'number' ? 'learned when the volume changes'
    : m.full_measured ? `${Math.round(m.full_db)} dB` : `about ${Math.round(m.full_db)} dB (estimated until played at ${m.full_volume})`;
  return `
      <div class="w-full flex flex-wrap items-center gap-x-6 gap-y-2 pt-2 mt-1 border-t border-outline-v/20 text-xs text-outline">
        <span class="font-label uppercase tracking-[0.12em] font-bold text-primary-dim">Meters</span>
        <label class="flex items-center gap-3" title="Move the needles later or earlier to match what you hear (the device keeps some sound before playing it)">
          <span>Timing</span>
          <input type="range" min="-1000" max="1000" step="10" value="${m.delay_ms}" class="np-volume w-32" style="--fill:${(m.delay_ms + 1000) / 20}%"
            data-udn="${udn}" oninput="_showMeterDelay(this)" onchange="saveMeterSettings('${udn}', { delay_ms: Number(this.value) })" aria-label="Meter timing for ${esc(d.name)}">
          <span class="w-24 text-on-surface tabular-nums" data-delay-label>${_delayLabel(m.delay_ms)}</span>
        </label>
        <button class="text-primary hover:underline" data-udn="${udn}" data-name="${esc(d.name)}" onclick="Calibration.open(this.dataset.udn, this.dataset.name)"
          title="Play a click on this device and tap along: the timing is measured"><i class="bi bi-hand-index"></i> Calibrate…</button>
        <label class="flex items-center gap-2" title="Like an amp's meters: turn the volume up, the needles go up">
          <input type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0" ${m.follow_volume ? 'checked' : ''}
            onchange="saveMeterSettings('${udn}', { follow_volume: this.checked })">
          <span>Follow the volume</span>
        </label>
        <span class="${m.follow_volume ? '' : 'opacity-50'}" title="0 dB on the meters is a loud passage at the max volume set above, as on an amp at full power; lower volumes read lower">
          Full scale at volume ${m.full_volume >= 100 ? 100 : m.full_volume}: <span class="text-on-surface tabular-nums">${full}</span></span>
        <label class="flex items-center gap-2 ${WaxDesign.token(null, 'meter-face') === 'blue' ? '' : 'hidden'}" title="The amplifier's rated power per channel: the blue meters' watts scale (full power at the max volume)">
          <span>Rated power</span>
          <input type="number" min="1" max="5000" step="1" value="${m.power_w || 150}" class="w-20 bg-surface border border-outline-v/40 rounded-md text-xs text-on-surface py-0.5 px-2"
            onchange="saveMeterSettings('${udn}', { power_w: Math.max(1, Math.min(5000, Math.round(Number(this.value) || 150))) })" aria-label="Rated power for ${esc(d.name)}">
          <span>W</span>
        </label>
      </div>`;
}

function _showMeterDelay(input) {
  const ms = Number(input.value);
  input.style.setProperty('--fill', `${(ms + 1000) / 20}%`);
  input.closest('label').querySelector('[data-delay-label]').textContent = _delayLabel(ms);
}

async function saveMeterSettings(udn, changes) {
  try {
    const r = await fetch('/api/renderers/meters', { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ udn, ...changes }) });
    const body = await r.json();
    if (!r.ok) throw new Error(body.error || r.status);
  } catch (e) {
    toast(String(e.message || 'Could not save'), 'error');
  }
  renderDeviceSettings();
  if (typeof pollPlayer === 'function') pollPlayer();  // the Now Playing screen takes it at once
}

// ── appearance: one theme for the whole app (server/appearance.py, static/wax-design/theme.js) ──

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
}

/** The text size of this browser only (static/wax-design/theme.js): nothing is sent to the server. */
function setTextSizeSetting(select) {
  WaxDesign.setTextSize(select.value);
}

async function setTheme(select) {
  const before = WaxDesign.theme();
  WaxDesign.apply(select.value);  // at once; every other page follows with its next status
  try {
    await apiPost('/api/settings/theme', { theme: select.value });
  } catch (e) {
    WaxDesign.apply(before);
    toast('Could not change the theme', 'error');
  }
}

document.addEventListener('wx-themechange', () => {
  renderThemeSetting();
  if (document.getElementById('settings-devices')?.children.length) renderDeviceSettings();  // the rated power is for the blue meters
});

// ── queue: one per device (like Roon) or one for every device (like Spotify), server/player.py zones ──

const _QUEUE_MODE_HELP = {
  device: 'Like Roon: each device has its own queue, and each browser chooses the device it plays on. A browser playing for itself is seen only there. Choosing another device while music plays takes the music along, unless that device is already playing.',
  shared: 'Like Spotify: one queue and one current device for every browser. Choosing another device moves the queue there, playing or paused.',
};

function _showQueueMode(mode) {
  const select = document.getElementById('queue-mode');
  if (!select || !mode) return;
  select.value = mode;
  document.getElementById('queue-mode-help').textContent = _QUEUE_MODE_HELP[mode] || '';
}

async function setQueueMode(select) {
  try {
    const r = await apiPost('/api/settings/queue_mode', { mode: select.value });
    _showQueueMode(r.queue_mode);
    toast(r.queue_mode === 'shared' ? 'One queue for every device' : 'A queue per device', 'success');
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
    await apiPost('/api/renderers/max_volume', { udn: input.dataset.udn, max_volume: Number(input.value) });
    toast(Number(input.value) >= 100 ? 'No volume limit' : `Volume limited to ${input.value}`);
    if (typeof _schedulePoll === 'function') _schedulePoll(0);  // the slider picks up the new limit
  } catch (e) {
    toast('Could not save the limit', 'error');
  }
}

const _CHECK_LABELS = { 0: 'Off: at the hourly scan', 1: 'Every minute', 5: 'Every 5 minutes', 15: 'Every 15 minutes', 60: 'Every hour' };

/** How often new music is looked for between scans (server/scanner.py check_minutes). */
async function setScanCheck(select) {
  try {
    await apiPost('/api/settings/scan_check', { minutes: Number(select.value) });
    toast(Number(select.value) ? `New music is looked for ${_CHECK_LABELS[select.value].toLowerCase()}` : 'New music is found at the hourly scan');
  } catch (e) {
    toast('Could not save the setting', 'error');
  }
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
  const el = document.getElementById('settings-scan');
  if (scan.running) {
    el.textContent = `Scanning: ${scan.phase}${scan.total ? ` ${scan.done}/${scan.total}` : ''}…`;
  } else if (scan.finished_at) {
    const c = scan.changes || {};
    el.textContent = `Last scan ${new Date(scan.finished_at * 1000).toLocaleString()}: ${c.files ?? '?'} files, ${c.albums ?? '?'} albums` +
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
  const r = await fetch(`/api/libraries/${op}`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  const s = await r.json();
  if (!r.ok) {
    toast(s.error || 'Could not change the folders', 'error');
    return false;
  }
  renderSettings();
  setTimeout(pollStatus, 500);
  return true;
}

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
    const res = await fetch(`/api/fs?path=${encodeURIComponent(path || document.getElementById('folder-input').value || '')}`);
    r = await res.json();
    if (!res.ok) throw new Error(r.error);
  } catch (e) {
    box.innerHTML = `<p class="text-sm text-danger px-2 py-2">${esc(e.message || 'Cannot open this folder')}</p>`;
    return;
  }
  _browsePath = r.path;
  document.getElementById('folder-input').value = r.path;
  const row = (icon, label, path) => `<button class="queue-row w-full text-left" data-path="${esc(path)}" onclick="browseFolders(this.dataset.path)">
      <i class="bi ${icon} text-outline text-lg"></i><span class="text-sm text-on-surface truncate">${esc(label)}</span><span></span></button>`;
  box.innerHTML = `
    <div class="flex items-center justify-between gap-2 px-2 pb-2">
      <span class="font-mono text-xs text-outline break-all">${esc(r.path)}</span>
      <button class="btn-primary-new shrink-0" onclick="addFolder()"><i class="bi bi-check2"></i> Use this folder</button>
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
  button.classList.toggle('hidden', !parts.length);
  renderTrash();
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
  document.getElementById('trash-row').classList.toggle('hidden', !t.trash_files);
  document.getElementById('trash-usage').textContent = `Trash: ${t.trash_files} file${t.trash_files === 1 ? '' : 's'}, ${fmtSize(t.trash_size)}. Restore them by hand, or empty it.`;
  document.getElementById('trash-empty').disabled = !t.local || !t.writable;
}

function _removalHelp(t) {
  return !t.local
    ? 'Files can only be removed from your local network, not through a remote connection.'
    : !t.writable
      ? 'The music folder is read-only for wax-player: in Docker, mount it without ":ro" to remove files. Nothing else is ever changed.'
      : 'Duplicates are fixed from Review…: a copy you fix goes to a .wax-trash folder at the top of its music folder, after two confirmations. Your likes, tags and plays go to the copy you keep.';
}

async function _filesPost(path, body) {
  const r = await fetch(path, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(body) });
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
      : `${error ? '' : `<button class="shrink-0 text-xs text-outline hover:text-primary" data-g="${gi}" data-id="${a.id}" onclick="keepInstead(this)">Keep this one</button>`}
         ${_canRemove() && fixable
           ? `<button class="shrink-0 btn-ghost-new btn-danger text-xs" data-id="${a.id}" data-keep="${other}" onclick="startRemove(this)"><i class="bi bi-trash3"></i> Fix…</button>`
           : `<button class="shrink-0 detail-overlay-btn" data-path="${esc(a.folder)}" onclick="copyDuplicatePath(this.dataset.path)"
                title="Copy the folder path" aria-label="Copy the folder path"><i class="bi bi-clipboard text-sm"></i></button>`}`;
    return `
    <div class="flex flex-wrap sm:flex-nowrap items-center gap-3 rounded-lg px-3 py-2 ${keep ? 'bg-surface-high' : ''}">
      <button class="shrink-0 w-12 h-12 rounded overflow-hidden bg-surface-high" data-id="${a.id}" onclick="openDuplicateAlbum(this.dataset.id)" aria-label="Open the album">
        ${a.art_hash ? `<img src="${artUrl(a, 300)}" alt="" class="w-full h-full object-cover" loading="lazy">` : '<i class="bi bi-disc text-outline"></i>'}
      </button>
      <div class="flex-1 min-w-0">
        <p class="text-sm text-on-surface truncate"><button class="hover:text-primary text-left" data-id="${a.id}" onclick="openDuplicateAlbum(this.dataset.id)">${esc(a.title)}</button>
          <span class="text-outline">· ${esc(a.artist)}</span></p>
        <p class="text-xs text-outline">${esc(a.format || '?')} · ${a.track_count} track${a.track_count === 1 ? '' : 's'} · ${fmtDuration(a.duration)}${error || keep ? '' : ' · <span class="text-amber">can remove</span>'}</p>
        <p class="font-mono text-xs text-outline break-all select-all">${esc(a.folder)}</p>
      </div>
      <div class="flex items-center gap-3 ml-auto">${actions}</div>
    </div>`;
  }).join('');
  const pick = !error && _canRemove()
    ? `<input type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0 mr-2 align-[-2px]" data-g="${gi}"
         ${_selected.has(gi) ? 'checked' : ''} onchange="selectDuplicate(this)" aria-label="Select to fix">`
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
      <button class="btn-ghost-new text-xs" onclick="selectDuplicates('warnings')">Select all</button>
      <button class="btn-ghost-new text-xs" onclick="selectDuplicates('same')" title="Copies made of the same files: the safest to fix">Select the same files</button>
      ${_selected.size ? '<button class="btn-ghost-new text-xs" onclick="selectDuplicates(\'none\')">Clear</button>' : ''}
      <span class="flex-1"></span>
      <button id="fix-selected" class="btn-ghost-new btn-danger text-xs" ${n ? '' : 'disabled'} onclick="startFixSelected()">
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
  try {
    await navigator.clipboard.writeText(path);
    toast('Folder path copied');
  } catch (e) {
    toast('Select the path to copy it', 'error');  // the clipboard needs https or localhost
  }
}

// ── the two confirmations ──

function _confirmStep2(expected, label, run, exact = false, icon = 'bi-trash3') {
  const body = document.getElementById('remove-body');
  body.insertAdjacentHTML('beforeend', `
    <div id="remove-step2" class="space-y-2 pt-2 border-t border-outline-v/30">
      <p>To confirm, type <span class="font-mono text-danger">${esc(expected)}</span></p>
      <input id="remove-typed" type="text" autocomplete="off" spellcheck="false"
             class="w-full bg-surface-low border border-outline-v/40 rounded-md text-sm text-on-surface py-2 px-3">
      <div class="flex justify-end gap-2 pt-1">
        <button class="btn-ghost-new" data-dismiss="modal">Cancel</button>
        <button id="remove-go" class="btn-danger-solid" disabled><i class="bi ${icon}"></i> ${esc(label)}</button>
      </div>
    </div>`);
  const input = document.getElementById('remove-typed');
  const go = document.getElementById('remove-go');
  const same = v => exact ? v.trim() === expected : v.trim().toLowerCase() === expected.trim().toLowerCase();
  input.addEventListener('input', () => { go.disabled = !same(input.value); });
  go.addEventListener('click', async () => {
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
