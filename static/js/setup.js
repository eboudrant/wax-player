// ─────────────────────────────────────────────────────────────────
//  SETUP WIZARD: first launch (library empty, setup never finished)
//  1. music folder(s)  2. device to play on  3. album info online or not
// ─────────────────────────────────────────────────────────────────

const _setup = { step: 0, state: null, online: true, path: '', poll: null };
const SETUP_STEPS = ['folder', 'device', 'online'];

async function maybeShowSetup() {
  try {
    _setup.state = await apiGet('/api/setup');
  } catch (e) {
    return false;  // an older server, or offline: no wizard
  }
  if (!_setup.state.needed) return false;
  _setup.online = _setup.state.metadata_online;
  document.getElementById('setup-wizard').classList.remove('hidden');
  document.body.style.overflow = 'hidden';
  _setupRender();
  return true;
}

function _setupFolders() {
  return (_setup.state?.folders || []).filter(f => f.available);
}

function _setupRender() {
  const step = SETUP_STEPS[_setup.step];
  document.getElementById('setup-dots').innerHTML = SETUP_STEPS.map((_, i) =>
    `<span class="w-2 h-2 rounded-full ${i === _setup.step ? 'bg-primary' : i < _setup.step ? 'bg-primary-dim/60' : 'bg-outline-v'}"></span>`).join('');
  document.getElementById('setup-back').classList.toggle('invisible', _setup.step === 0);
  clearTimeout(_setup.poll);
  if (step === 'folder') _setupFolderStep();
  if (step === 'device') _setupDeviceStep();
  if (step === 'online') _setupOnlineStep();
}

function _setupButtons(nextLabel, nextEnabled, hint = '') {
  const next = document.getElementById('setup-next');
  next.innerHTML = nextLabel;
  Locked.set(next, nextEnabled ? '' : 'Add the folder of your music first.');
  document.getElementById('setup-hint').textContent = hint;
}

// ── 1. music folders ─────────────────────────────────────

function _setupFolderStep() {
  const folders = _setupFolders();
  document.getElementById('setup-step').dataset.html = '';  // the device step draws itself again after Back
  document.getElementById('setup-step').innerHTML = `
    <h2 id="setup-title" class="font-headline font-bold text-3xl md:text-4xl text-on-surface mb-3">Where is your music?</h2>
    <p class="text-sm text-on-surface-v mb-8">Choose the folder that holds your FLAC, MP3, WAV, AIFF and AAC (.m4a) files. Wax Player only reads it:
      nothing is moved, renamed or retagged. You can add more folders later in Settings.</p>
    <div id="setup-folders" class="space-y-2 mb-6">${folders.map(f => `
      <div class="flex items-center gap-3 bg-surface-low rounded-lg px-4 py-3">
        <i class="bi bi-folder2-open text-primary text-xl"></i>
        <p class="flex-1 min-w-0 font-mono text-sm text-on-surface break-all">${esc(f.display)}</p>
        <i class="bi bi-check2 text-green"></i>
      </div>`).join('')}</div>
    <div class="bg-surface-low rounded-lg p-2">
      <div class="flex items-center justify-between gap-2 px-2 pb-2">
        <span id="setup-path" class="font-mono text-xs text-outline break-all"></span>
        <button class="btn-primary-new shrink-0" data-on-click="setupAddFolder()"><i class="bi bi-plus-lg"></i> Use this folder</button>
      </div>
      <div id="setup-browser" class="max-h-72 overflow-y-auto"></div>
    </div>
    <p class="text-xs text-outline mt-3">In Docker, the music must be mounted into the container first (e.g. <code>-v /path/to/music:/music:ro</code>).</p>`;
  _setupButtons('Next <i class="bi bi-arrow-right"></i>', folders.length > 0, folders.length ? '' : 'Add a folder to continue');
  setupBrowse(_setup.path || (folders[0] ? '' : '~'));
}

/** `path`: a folder, '~' for the home folder, '' for the music folder already set. */
async function setupBrowse(path) {
  const box = document.getElementById('setup-browser');
  if (!box) return;
  let r;
  try {
    const res = await fetch(`/api/fs?path=${encodeURIComponent(path)}`, { headers: waxHeaders() });
    r = await res.json();
    if (!res.ok) throw new Error(r.error);
  } catch (e) {
    box.innerHTML = `<p class="text-sm text-danger px-2 py-2">${esc(e.message || 'Cannot open this folder')}</p>`;
    return;
  }
  _setup.path = r.path;
  document.getElementById('setup-path').textContent = r.path;
  const row = (icon, label, p) => `<button class="queue-row w-full text-left" data-path="${esc(p)}" data-on-click="setupBrowse(this.dataset.path)">
      <i class="bi ${icon} text-outline text-lg"></i><span class="text-sm text-on-surface truncate">${esc(label)}</span><span></span></button>`;
  box.innerHTML = (r.parent ? row('bi-arrow-90deg-up', '..', r.parent) : '') +
    (r.folders.map(f => row('bi-folder', f, `${r.path.replace(/\/$/, '')}/${f}`)).join('') || '<p class="text-xs text-outline px-2 py-1">No sub-folders.</p>');
}

async function setupAddFolder() {
  try {
    const r = await fetch('/api/libraries/add', { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ path: _setup.path }) });
    const s = await r.json();
    if (!r.ok) throw new Error(s.error);
    _setup.state.folders = s.folders;
    _setup.path = '';
    toast('Folder added, scanning it now', 'success');
  } catch (e) {
    toast(e.message || 'Could not add this folder', 'error');
    return;
  }
  _setupFolderStep();
}

// ── 2. device ────────────────────────────────────────────

async function _setupDeviceStep() {
  let r = { renderers: [], searching: false };
  try {
    r = await apiGet('/api/renderers');
    r.renderers = r.renderers.filter(d => !d.udn?.startsWith('browser:'));  // where else than here
  } catch (e) { /* shown as none found */ }
  if (SETUP_STEPS[_setup.step] !== 'device') return;
  const selected = r.renderers.find(d => d.selected);
  const list = r.renderers.map(d => `
    <button class="w-full flex items-center gap-3 rounded-lg px-4 py-3 text-left transition-colors ${d.selected ? 'bg-primary/15 ring-1 ring-primary/50' : 'bg-surface-low hover:bg-surface-high'}"
            data-udn="${esc(d.udn)}" data-on-click="setupSelectDevice(this.dataset.udn)">
      <i class="bi bi-speaker text-xl ${d.selected ? 'text-primary' : 'text-outline'}"></i>
      <span class="flex-1 min-w-0">
        <span class="block text-sm text-on-surface truncate">${esc(d.name)}</span>
        <span class="block text-xs text-outline truncate">${d.rooms?.length ? esc(d.rooms.join(', ')) : `${esc([d.manufacturer, d.model].filter(Boolean).join(' '))} · ${esc(d.host)}`}</span>
      </span>
      ${d.selected ? '<i class="bi bi-check2 text-primary"></i>' : ''}
    </button>`).join('');
  const html = `
    <h2 id="setup-title" class="font-headline font-bold text-3xl md:text-4xl text-on-surface mb-3">Where do you listen?</h2>
    <p class="text-sm text-on-surface-v mb-8">Wax Player plays on UPnP / DLNA players on your network: streamers, amplifiers, AV receivers,
      some speakers and TVs. The music goes straight from Wax Player to the device, without transcoding.</p>
    <div class="space-y-2">${list || `<p class="text-sm text-outline bg-surface-low rounded-lg px-4 py-4">
      ${r.searching ? 'Searching your network…' : `No device found yet. Check that it is on and on the same network as Wax Player.
        <span class="block mt-2 text-on-surface-v">Meanwhile you can listen in this browser: “This browser”, with the speaker button at the top.</span>`}</p>`}</div>
    <div class="flex justify-center pt-4">
      <button class="btn-ghost-new" data-on-click="setupSearchDevices()" ${r.searching ? 'disabled' : ''}>
        ${r.searching ? '<span class="inline-block w-3 h-3 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></span> Searching…'
          : '<i class="bi bi-arrow-repeat"></i> Search again'}</button>
    </div>`;
  const box = document.getElementById('setup-step');
  if (box.dataset.html !== html) {  // a redraw under the pointer would swallow the click
    box.dataset.html = html;
    box.innerHTML = html;
  }
  _setupButtons(selected ? 'Next <i class="bi bi-arrow-right"></i>' : 'Skip for now <i class="bi bi-arrow-right"></i>', true,
    selected ? '' : 'You can choose later with the speaker button');
  clearTimeout(_setup.poll);  // one search at a time
  _setup.poll = setTimeout(_setupDeviceStep, r.searching ? 1000 : 4000);
}

async function setupSearchDevices() {
  try {
    await apiPost('/api/renderers/search');
  } catch (e) { /* the list says none found */ }
  _setupDeviceStep();
}

async function setupSelectDevice(udn) {
  try {
    const s = await apiPost('/api/renderers/select', { udn });
    if (typeof _applyState === 'function') _applyState(s);
  } catch (e) {
    toast('Could not select this device', 'error');
  }
  _setupDeviceStep();
}

// ── 3. album info online ─────────────────────────────────

function _setupOnlineStep() {
  const locked = _setup.state.metadata_online_locked;
  const card = (value, icon, title, text) => `
    <button class="w-full flex items-start gap-4 rounded-lg px-4 py-4 text-left transition-colors ${_setup.online === value ? 'bg-primary/15 ring-1 ring-primary/50' : 'bg-surface-low hover:bg-surface-high'}"
            data-on-click="setupChooseOnline(${value})" ${Locked.html(locked && _setup.online !== value && 'The project file of this server says so, with METADATA_ONLINE.')} aria-pressed="${_setup.online === value}">
      <i class="bi ${icon} text-xl ${_setup.online === value ? 'text-primary' : 'text-outline'} mt-0.5"></i>
      <span class="flex-1">
        <span class="block text-sm text-on-surface font-medium">${title}</span>
        <span class="block text-xs text-outline mt-1">${text}</span>
      </span>
      ${_setup.online === value ? '<i class="bi bi-check2 text-primary"></i>' : ''}
    </button>`;
  const box = document.getElementById('setup-step');
  box.dataset.html = '';
  box.innerHTML = `
    <h2 id="setup-title" class="font-headline font-bold text-3xl md:text-4xl text-on-surface mb-3">Album info and covers</h2>
    <p class="text-sm text-on-surface-v mb-8">Wax Player can complete your library with release dates, labels, album stories and missing covers.</p>
    <div class="space-y-2">
      ${card(true, 'bi-globe2', 'Look them up online', 'Album titles and artists are sent to MusicBrainz, Wikipedia, Apple and Deezer. No account needed.')}
      ${card(false, 'bi-wifi-off', 'Stay offline', 'Only the tags and covers in your files are used. Nothing leaves your network, unless you set it up yourself.')}
    </div>
    ${locked ? '<p class="text-xs text-outline mt-3">Set by the METADATA_ONLINE environment variable.</p>' : ''}`;
  _setupButtons('<i class="bi bi-play-fill"></i> Start listening', true, 'Your library is scanned next');
}

function setupChooseOnline(value) {
  _setup.online = value;
  _setupOnlineStep();
}

// ── navigation ───────────────────────────────────────────

function setupBack() {
  if (_setup.step > 0) _setup.step--;
  _setupRender();
}

async function setupNext(e) {
  if (e?.detail > 1) return;  // a double click: the button is the next step's already
  if (_setup.step < SETUP_STEPS.length - 1) {
    _setup.step++;
    _setupRender();
    return;
  }
  const next = document.getElementById('setup-next');
  next.disabled = true;
  try {
    await apiPost('/api/setup/finish', { metadata_online: _setup.online });
  } catch (e) {
    next.disabled = false;
    toast('Could not save the setup', 'error');
    return;
  }
  clearTimeout(_setup.poll);
  document.getElementById('setup-wizard').classList.add('hidden');
  document.body.style.overflow = '';
  toast('Scanning your music', 'success');
  _syncAskedAt = Date.now();
  pollStatus();
}

Acts.add({ setupAddFolder, setupBack, setupBrowse, setupChooseOnline, setupNext, setupSearchDevices, setupSelectDevice });
