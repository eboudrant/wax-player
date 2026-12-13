// ─────────────────────────────────────────────────────────────────
//  SETTINGS > BACKUP: a local folder, every day and on demand, the last N kept; download, restore (server/backup.py)
// ─────────────────────────────────────────────────────────────────

let _backup = null;

function _backupWhen(t) {
  return new Date(t * 1000).toLocaleString(undefined, { day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });
}

async function renderBackupSettings() {
  const box = document.getElementById('backup-settings');
  if (!box) return;
  try {
    _backup = await apiGet('/api/backup');
  } catch (e) {
    box.innerHTML = '<p class="text-danger text-sm">Could not read the backups.</p>';
    return;
  }
  const b = _backup, s = b.settings, st = b.status || {};
  const lan = b.local;
  const off = lan ? '' : 'disabled';
  const last = st.last_ok
    ? `Last backup ${_backupWhen(st.last_ok)} · ${fmtSize(st.last_size || 0)}`
    : 'No backup yet';
  const error = st.error ? `<p class="text-xs text-danger"><i class="bi bi-exclamation-triangle"></i> ${esc(st.error)}</p>` : '';
  const list = b.backups.length
    ? b.backups.map(x => `
      <li class="flex flex-wrap items-center gap-x-3 gap-y-1 py-2 border-t border-outline-v/20 first:border-t-0">
        <span class="flex-1 min-w-[10rem] text-sm text-on-surface">${_backupWhen(x.created)}${x.safety ? ' <span class="text-xs text-outline">· before a restore</span>' : ''}</span>
        <span class="text-xs text-outline">${fmtSize(x.size)}</span>
        <a class="btn-ghost-new ${lan ? '' : 'pointer-events-none opacity-40'}" href="/api/backup/download/${encodeURIComponent(x.name)}" download><i class="bi bi-download"></i> Download</a>
        <button class="btn-ghost-new" ${off} data-name="${esc(x.name)}" onclick="startRestore(this.dataset.name)"><i class="bi bi-arrow-counterclockwise"></i> Restore</button>
      </li>`).join('')
    : '<li class="py-2 text-sm text-outline">None yet.</li>';
  box.innerHTML = `
    <div class="bg-surface-low rounded-lg px-4 py-3 space-y-3">
      <div class="flex flex-wrap items-center gap-x-4 gap-y-2">
        <i class="bi bi-hdd text-xl text-primary"></i>
        <div class="flex-1 min-w-[12rem]">
          <p class="text-sm text-on-surface">Local folder</p>
          <p id="backup-folder" class="font-mono text-xs text-outline break-all">${esc(b.folder)}</p>
        </div>
        <label class="flex items-center gap-2 text-xs text-outline">
          <input id="backup-on" type="checkbox" ${s.local_on ? 'checked' : ''} ${off} onchange="saveBackupSettings({ local_on: this.checked })"> Every day</label>
      </div>
      <div class="flex flex-wrap items-center gap-x-4 gap-y-2 text-xs text-outline">
        <label class="flex items-center gap-2">at
          <input id="backup-time" type="time" value="${esc(s.time)}" ${off} onchange="saveBackupSettings({ time: this.value })"
                 class="bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1 px-2"></label>
        <label class="flex items-center gap-2">keep the last
          <select id="backup-keep" ${off} onchange="saveBackupSettings({ keep: Number(this.value) })"
                  class="bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1 pl-2 pr-8">
            ${b.keep_choices.map(n => `<option value="${n}" ${n === s.keep ? 'selected' : ''}>${n}</option>`).join('')}
          </select></label>
        <label class="flex items-center gap-2">
          <input id="backup-library" type="checkbox" ${s.include_library ? 'checked' : ''} ${off} onchange="saveBackupSettings({ include_library: this.checked })">
          also the library cache (bigger; a scan makes it again)</label>
      </div>
      <div class="flex flex-wrap items-center gap-2">
        <input id="backup-dir" type="text" placeholder="Another folder (a full path), empty for the default" value="${esc(s.dir)}" ${off}
               spellcheck="false" class="flex-1 min-w-[14rem] bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1.5 px-3 font-mono">
        <button class="btn-ghost-new" ${off} onclick="saveBackupSettings({ dir: document.getElementById('backup-dir').value })">Use this folder</button>
      </div>
      <div class="flex flex-wrap items-center gap-3">
        <button id="backup-now" class="btn-ghost-new" ${off || (st.running ? 'disabled' : '')} onclick="backupNow(this)"><i class="bi bi-cloud-arrow-up"></i> Back up now</button>
        <span id="backup-last" class="text-xs text-outline">${last}</span>
      </div>
      ${error}
      ${lan ? '' : '<p class="text-xs text-amber">Backups can only be changed, downloaded or restored from your local network.</p>'}
    </div>
    <ul id="backup-list" class="bg-surface-low rounded-lg px-4 py-1">${list}</ul>`;
}

async function saveBackupSettings(changes) {
  try {
    await _filesPost('/api/backup/settings', changes);
    toast('Backup settings saved', 'success');
  } catch (e) {
    toast(String(e.message), 'error');
  }
  renderBackupSettings();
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

function startRestore(name) {
  const x = (_backup?.backups || []).find(b => b.name === name);
  if (!x) return;
  document.getElementById('remove-title').textContent = 'Restore a backup';
  document.getElementById('remove-body').innerHTML = `
    <p>Your likes, tags, plays, listening history, chosen covers, settings and queues go back to how they were on
      <span class="text-on-surface font-semibold">${_backupWhen(x.created)}</span>.
      Anything since then is replaced.</p>
    <p class="text-xs text-outline"><i class="bi bi-shield-check text-primary"></i> Your current data is backed up first
      (listed as "before a restore"), so this can be undone.</p>
    <p class="text-xs text-outline">wax-player then starts again, which takes a few seconds. The music files are not touched.</p>
    <div id="remove-step1" class="flex justify-end gap-2">
      <button class="btn-ghost-new" data-dismiss="modal">Cancel</button>
      <button id="remove-next" class="btn-ghost-new btn-danger">Continue…</button>
    </div>`;
  AppModal.show('remove-modal');
  document.getElementById('remove-next').addEventListener('click', () => {
    document.getElementById('remove-step1').remove();
    _confirmStep2('RESTORE', 'Restore', async typed => {
      try {
        await _filesPost('/api/backup/restore', { name, confirm: typed });
        AppModal.hide('remove-modal');
        toast('Restoring: wax-player starts again in a few seconds', 'success');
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
      const r = await fetch('/api/backup', { cache: 'no-store' });
      if (r.ok && (down || tries >= 4)) return location.reload();
    } catch (e) { down = true; }
    if (++tries < 60) wait();
    else toast('wax-player has not started again: look at its log', 'error');
  };
  wait();
}
