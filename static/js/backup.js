// ─────────────────────────────────────────────────────────────────
//  SETTINGS > BACKUP: a local folder and Google Drive, every day and on demand, the last N kept on each; download,
//  restore (server/backup.py, server/gdrive.py: the Drive is connected with a code entered at google.com/device)
// ─────────────────────────────────────────────────────────────────

let _backup = null;
let _drivePoll = null;
let _backupSummary = () => {};  // the line in the list of Settings, with the hour as it is now
let _backupAgain = 0;  // while one is being made: looked at again
let _backupAll = false;  // the whole list of backups shown, not only the last three
const _BACKUPS_SHOWN = 3;

function _backupWhen(t) {
  return new Date(t * 1000).toLocaleString(undefined, { day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });
}

/** `saved`: the fields that were just saved: they show what the server made of them. What is typed in another one stays. */
async function renderBackupSettings(saved = [], opened = false) {
  const box = document.getElementById('backup-settings');
  if (!box) return;
  try {
    _backup = await apiGet('/api/backup');
  } catch (e) {
    box.innerHTML = '<p class="text-danger text-sm">Could not read the backups.</p>';
    return;
  }
  const b = _backup, s = b.settings, st = b.status || {};
  clearTimeout(_backupAgain);
  if (st.running) _backupAgain = setTimeout(_backupOver, 10000);
  const lan = b.local;
  const why = lan ? '' : 'You can do this only on your local network.', locked = Locked.html(why), off = lan ? '' : 'disabled aria-describedby="backup-lan"';
  const last = st.last_ok
    ? `Last backup ${_backupWhen(st.last_ok)} · ${fmtSize(st.last_size || 0)}`
    : 'No backup yet';
  const error = st.error ? `<p class="text-xs text-danger"><i class="bi bi-exclamation-triangle"></i> ${esc(st.error)}</p>` : '';
  const drive = b.drive || { backups: [] };
  const all = [...b.backups, ...(drive.backups || [])].sort((x, y) => y.created - x.created);
  const where = s.local_on && s.drive_on ? 'the folder and Google Drive' : s.drive_on ? 'Google Drive' : s.local_on ? 'the folder' : '';
  const day = st.last_ok ? new Date(st.last_ok * 1000).toLocaleDateString(undefined, { day: 'numeric', month: 'short' }) : '';
  _backupSummary = () => SettingsNav.summary('backup', st.error ? 'the last backup failed' : where ? `every day at ${s.time} · ${day ? `last ${day}` : 'none yet'}` : 'off',
    st.error ? '<span class="settings-badge">failed</span>' : '');
  _backupSummary();
  const list = all.length
    ? all.map((x, i) => `
      <li class="${i >= _BACKUPS_SHOWN && !_backupAll ? 'hidden ' : ''}flex flex-wrap items-center gap-x-3 gap-y-1 py-2 border-t border-outline-v/20 first:border-t-0">
        <span class="flex-1 min-w-[10rem] text-sm text-on-surface">
          <i class="bi ${x.where === 'drive' ? 'bi-cloud' : 'bi-hdd'} text-outline mr-1" title="${x.where === 'drive' ? 'Google Drive' : 'Local folder'}"></i>
          ${_backupWhen(x.created)}${x.safety ? ` <span class="text-xs text-outline">· before ${x.name.includes('-before-update-') ? 'a new version' : 'a restore'}</span>` : ''}</span>
        <span class="text-xs text-outline">${fmtSize(x.size)}</span>
        ${x.where === 'drive' ? '' : `<a class="btn-ghost-new ${lan ? '' : 'pointer-events-none opacity-40'}" href="/api/backup/download/${encodeURIComponent(x.name)}?profile=${encodeURIComponent(WaxProfile.get())}" download><i class="bi bi-download"></i> Download</a>`}
        <button class="btn-ghost-new" ${locked} data-key="${esc(x.where === 'drive' ? x.id : x.name)}" data-where="${x.where}" data-on-click="startRestore(this.dataset.key, this.dataset.where)"><i class="bi bi-arrow-counterclockwise"></i> Restore</button>
      </li>`).join('')
    : `<li class="py-2 text-sm text-outline">${lan ? 'None yet.' : 'Listed on your local network only.'}</li>`;
  const typed = opened ? [] : [...box.querySelectorAll('input[type=text], input[type=password]')].filter(i => i.value !== i.defaultValue && !saved.includes(i.id)).map(i => [i.id, i.value]);
  box.innerHTML = `
    <div id="backup-now-row" class="flex flex-wrap items-center gap-x-4 gap-y-2 bg-surface-low rounded-lg px-4 py-3">
      <i class="bi bi-cloud-arrow-up text-xl text-primary"></i>
      <span class="flex-1 min-w-[12rem] text-sm text-on-surface">${last}<span class="block text-xs text-outline">${where ? `to ${where}` : 'turn a destination on first'}</span></span>
      <button id="backup-now" class="btn-primary-new" ${Locked.html(why || (st.running ? 'A backup is being made.' : !s.local_on && !s.drive_on ? 'Turn on a place for backups below first.' : ''))} data-on-click="backupNow(this)"><i class="bi bi-cloud-arrow-up"></i> Back up now</button>
    </div>
    ${error}
    ${lan ? '' : '<p id="backup-lan" class="text-xs text-amber">Backups can only be changed, downloaded or restored from your local network.</p>'}
    <div id="backup-local" class="bg-surface-low rounded-lg px-4 py-3 space-y-3">
      <div class="flex flex-wrap items-center gap-x-4 gap-y-2">
        <i class="bi bi-hdd text-xl text-primary"></i>
        <div class="flex-1 min-w-[12rem]">
          <p class="text-sm text-on-surface">Local folder</p>
          <p id="backup-folder" class="font-mono text-xs text-outline break-all">${esc(b.folder)}</p>
        </div>
        <label class="flex items-center gap-2 text-xs text-outline">
          <input id="backup-on" type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0" ${s.local_on ? 'checked' : ''} ${off} data-on-change="saveBackupSettings({ local_on: this.checked })"> Every day</label>
      </div>
      <div class="flex flex-wrap items-center gap-x-4 gap-y-2 text-xs text-outline">
        <label class="flex items-center gap-2">at
          <input id="backup-time" type="time" value="${esc(s.time)}" ${off} data-on-change="backupTimeTyped(this)"
                 class="bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1 px-2"></label>
        <label class="flex items-center gap-2">keep the last
          <select id="backup-keep" ${off} data-on-change="saveBackupSettings({ keep: Number(this.value) })"
                  class="settings-select">
            ${b.keep_choices.map(n => `<option value="${n}" ${n === s.keep ? 'selected' : ''}>${n}</option>`).join('')}
          </select></label>
        <label class="flex items-center gap-2">
          <input id="backup-library" type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0" ${s.include_library ? 'checked' : ''} ${off} data-on-change="saveBackupSettings({ include_library: this.checked })">
          also the library cache (bigger; a scan makes it again)</label>
      </div>
      <div class="flex flex-wrap items-center gap-2">
        <input id="backup-dir" type="text" aria-label="Backup folder" placeholder="Another folder (a full path), empty for the default" value="${esc(s.dir)}" ${off}
               spellcheck="false" class="flex-1 min-w-[14rem] bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1.5 px-3 font-mono">
        <button class="btn-ghost-new" ${off} data-on-click="saveBackupDir()">Use this folder</button>
      </div>
    </div>
    ${_driveCard(drive, s, st, off)}`;
  for (const [id, value] of typed) if (document.getElementById(id)) document.getElementById(id).value = value;
  // the backups, to restore: in the page's Careful box (index.html #backup-restore), the last three, then all on demand
  document.getElementById('backup-list').innerHTML = list;
  const more = document.getElementById('backup-more');
  more.textContent = `Show all ${all.length}`;
  more.classList.toggle('hidden', all.length <= _BACKUPS_SHOWN || _backupAll);
  _watchDriveCode(drive);
}

function showAllBackups() {
  _backupAll = true;
  document.querySelectorAll('#backup-list li.hidden').forEach(li => li.classList.remove('hidden'));
  document.getElementById('backup-more').classList.add('hidden');
}

function _driveCard(d, s, st, off) {
  const head = (sub, right = '') => `
      <div class="flex flex-wrap items-center gap-x-4 gap-y-2">
        <i class="bi bi-cloud text-xl text-primary"></i>
        <div class="flex-1 min-w-[12rem]">
          <p class="text-sm text-on-surface">Google Drive</p>
          <p class="text-xs text-outline break-all">${sub}</p>
        </div>${right}
      </div>`;
  const field = 'bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1.5 px-3 font-mono';
  let body;
  if (!d.configured) {
    body = head('Not set up') + `
      <p class="text-xs text-outline">Google needs an API client of your own, made once in Google Cloud (free, a few minutes):
        the steps are in the README, under "Backups to Google Drive". Then paste its client ID and secret here.
        Wax Player only sees the files it creates in your Drive.</p>
      <div class="flex flex-wrap items-center gap-2">
        <input id="drive-client-id" type="text" aria-label="Client ID" placeholder="Client ID (…apps.googleusercontent.com)" ${off} spellcheck="false" autocomplete="off" class="flex-1 min-w-[14rem] ${field}">
        <input id="drive-client-secret" type="password" aria-label="Client secret" placeholder="Client secret" ${off} autocomplete="off" class="flex-1 min-w-[10rem] ${field}">
        <button class="btn-ghost-new" ${off} data-on-click="saveDriveClient()">Save</button>
      </div>`;
  } else if (!d.connected) {
    const p = d.pending;
    const code = p && p.user_code && !p.error
      ? `<div class="rounded-md border border-primary/40 px-4 py-3 space-y-1">
          <p class="text-xs text-outline">On any phone or computer, open
            <a class="text-primary underline" href="${esc(p.verification_url)}" target="_blank" rel="noopener">${esc(p.verification_url.replace(/^https?:\/\//, ''))}</a>
            and enter this code:</p>
          <p id="drive-code" class="font-mono text-2xl tracking-widest text-on-surface">${esc(p.user_code)}</p>
          <p class="text-xs text-outline">Waiting for Google… this page updates by itself.</p>
        </div>`
      : '';
    const err = p && p.error ? `<p class="text-xs text-danger"><i class="bi bi-exclamation-triangle"></i> ${esc(p.error)}</p>` : '';
    body = head('Not connected', `<button id="drive-connect" class="btn-ghost-new" ${off} data-on-click="connectDrive(this)"><i class="bi bi-link-45deg"></i> ${code ? 'New code' : 'Connect'}</button>`)
      + code + err + `<button class="text-xs text-outline underline" ${off} data-on-click="forgetDriveClient()">Use another API client</button>`;
  } else {
    const last = st.drive_last_ok ? `Last upload ${_backupWhen(st.drive_last_ok)} · ${fmtSize(st.drive_last_size || 0)}` : 'Nothing uploaded yet';
    const errs = [st.drive_error, d.error].filter(Boolean)
      .map(e => `<p class="text-xs text-danger"><i class="bi bi-exclamation-triangle"></i> ${esc(e)}</p>`).join('');
    body = head(`${esc(d.account || 'Connected')} · folder "wax-player backups"`, `
        <label class="flex items-center gap-2 text-xs text-outline">
          <input id="drive-on" type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0" ${s.drive_on ? 'checked' : ''} ${off} data-on-change="saveBackupSettings({ drive_on: this.checked })"> Every day</label>`) + `
      <div class="flex flex-wrap items-center gap-x-4 gap-y-2 text-xs text-outline">
        <label class="flex items-center gap-2">keep the last
          <select id="drive-keep" ${off} data-on-change="saveBackupSettings({ drive_keep: Number(this.value) })"
                  class="settings-select">
            ${(_backup.keep_choices || []).map(n => `<option value="${n}" ${n === s.drive_keep ? 'selected' : ''}>${n}</option>`).join('')}
          </select></label>
        <button class="underline" ${off} data-on-click="disconnectDrive()">Disconnect</button>
      </div>
      <p class="text-xs text-outline">${last}</p>${errs}`;
  }
  return `<div id="backup-drive" class="bg-surface-low rounded-lg px-4 py-3 space-y-3">${body}</div>`;
}

function _watchDriveCode(d) {
  // while a code is shown, look every 3 s whether it was entered
  clearTimeout(_drivePoll);
  const waiting = d && !d.connected && d.pending && d.pending.user_code && !d.pending.error;
  if (!waiting || !document.getElementById('backup-drive')) return;
  _drivePoll = setTimeout(async () => {
    const now = (await apiGet('/api/backup').catch(() => null))?.drive;
    // drawn again only when something changed: a folder being typed above stays
    if (!now || JSON.stringify([now.connected, now.pending]) === JSON.stringify([d.connected, d.pending])) return _watchDriveCode(d);
    await renderBackupSettings();
    if (now.connected) toast('Google Drive connected', 'success');
  }, 3000);
}

async function saveDriveClient() {
  try {
    await _filesPost('/api/backup/drive/client', {
      client_id: document.getElementById('drive-client-id').value,
      client_secret: document.getElementById('drive-client-secret').value,
    });
    toast('Google API client saved', 'success');
  } catch (e) {
    toast(String(e.message), 'error');
  }
  renderBackupSettings();
}

function forgetDriveClient() {
  _backup.drive = { ..._backup.drive, configured: false };
  const card = document.getElementById('backup-drive');
  card.outerHTML = _driveCard(_backup.drive, _backup.settings, _backup.status || {}, '');
}

async function connectDrive(btn) {
  btn.disabled = true;
  try {
    await _filesPost('/api/backup/drive/connect', {});
  } catch (e) {
    toast(String(e.message), 'error');
  }
  renderBackupSettings();
}

async function disconnectDrive() {
  if (!confirm('Disconnect Google Drive? The backups already there stay in your Drive.')) return;
  try {
    await _filesPost('/api/backup/drive/disconnect', {});
    toast('Google Drive disconnected', 'success');
  } catch (e) {
    toast(String(e.message), 'error');
  }
  renderBackupSettings();
}

/** A backup is being made: the card is drawn again once, when it is over, so that nobody loses what they do there meanwhile. */
async function _backupOver() {
  if (currentView !== 'settings') return;  // drawn anew with the next visit
  const b = await apiGet('/api/backup').catch(() => null);
  clearTimeout(_backupAgain);  // a setting was saved meanwhile, and the card drawn
  if (b && !b.status?.running) renderBackupSettings();
  else _backupAgain = setTimeout(_backupOver, 10000);
}

function saveBackupDir() { saveBackupSettings({ dir: document.getElementById('backup-dir').value }); }

async function saveBackupSettings(changes) {
  let saved = [];
  try {
    await _filesPost('/api/backup/settings', changes);
    if ('dir' in changes) saved = ['backup-dir'];
    toast('Backup settings saved', 'success');
  } catch (e) {
    toast(String(e.message), 'error');
  }
  renderBackupSettings(saved);
}

/** The hour: nothing is drawn again, somebody may still be typing in it. */
const backupTimeTyped = input => saveSoon(input, saveBackupTime);
async function saveBackupTime(input) {
  try {
    await _filesPost('/api/backup/settings', { time: input.value }, { keepalive: true });
    _backup.settings.time = input.value;
    _backupSummary();
    toast('Backup settings saved', 'success');
    if (!input.isConnected) renderBackupSettings();  // another setting drew the card meanwhile, with the hour of before
  } catch (e) {
    toast(String(e.message), 'error');
    renderBackupSettings();  // the hour as it was
  }
}

async function backupNow(btn) {
  btn.disabled = true;
  btn.innerHTML = '<i class="bi bi-hourglass-split"></i> Backing up…';
  try {
    const r = await _filesPost('/api/backup/now', {});
    const d = (r.status || {});
    toast(`Backed up · ${fmtSize(d.last_size || 0)}`, 'success');
  } catch (e) {
    toast(String(e.message), 'error');
  }
  renderBackupSettings();
}

function startRestore(key, where = 'local') {
  const x = where === 'drive'
    ? (_backup?.drive?.backups || []).find(b => b.id === key)
    : (_backup?.backups || []).find(b => b.name === key);
  if (!x) return;
  const name = x.name;
  document.getElementById('remove-title').textContent = 'Restore a backup';
  document.getElementById('remove-body').innerHTML = `
    <p>Your likes, tags, plays, listening history, chosen covers, settings and queues go back to how they were on
      <span class="text-on-surface font-semibold">${_backupWhen(x.created)}</span>.
      Anything since then is replaced.</p>
    <p class="text-xs text-outline"><i class="bi bi-shield-check text-primary"></i> Your current data is backed up first
      (listed as "before a restore"), so this can be undone.</p>
    <p class="text-xs text-outline">Wax Player then starts again, which takes a few seconds. The music files are not touched.</p>
    <div id="remove-step1" class="flex justify-end gap-2">
      <button class="btn-ghost-new" data-dismiss="modal">Cancel</button>
      <button id="remove-next" class="btn-ghost-new btn-danger">Continue…</button>
    </div>`;
  AppModal.show('remove-modal');
  document.getElementById('remove-next').addEventListener('click', () => {
    document.getElementById('remove-step1').remove();
    _confirmStep2('RESTORE', 'Restore', async typed => {
      try {
        await _filesPost('/api/backup/restore', { name, where, id: x.id, confirm: typed });
        AppModal.hide('remove-modal');
        toast('Restoring: Wax Player starts again in a few seconds', 'success');
        _reloadWhenBack();
      } catch (e) {
        toast(String(e.message), 'error');
        AppModal.hide('remove-modal');
      }
    }, true, 'bi-arrow-counterclockwise');
  });
}

function _reloadWhenBack() {
  // the server exits and is started again (Docker, launchd): reload once it answers
  let tries = 0, down = false;
  const wait = async () => {
    await new Promise(r => setTimeout(r, 2000));
    try {
      const r = await fetch('/api/status', { cache: 'no-store' });  // for everybody: what was restored may have other admins
      if (r.ok && (down || tries >= 4)) return location.reload();
    } catch (e) { down = true; }
    if (++tries < 60) wait();
    else toast('Wax Player has not started again: look at its log', 'error');
  };
  wait();
}

Acts.add({
  backupNow, backupTimeTyped, connectDrive, disconnectDrive, forgetDriveClient, saveBackupDir, saveBackupSettings, saveDriveClient, showAllBackups,
  startRestore,
});
