// ─────────────────────────────────────────────────────────────────
//  SETTINGS: music folders to scan (several allowed), rescan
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
}

function _renderScanSummary(scan) {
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
