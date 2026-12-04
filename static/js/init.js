// ─────────────────────────────────────────────────────────────────
//  INIT: load the library, follow scan progress
// ─────────────────────────────────────────────────────────────────

let _scanPoll = null;
let _lastScanFinished = 0;

function _renderStatus(s) {
  const badge = document.getElementById('nav-badge');
  const bar = document.getElementById('scan-progress');
  const scan = s.scan || {};
  if (scan.running) {
    const pct = scan.total ? Math.round((scan.done / scan.total) * 100) : 0;
    badge.textContent = scan.total ? `${scan.phase} ${scan.done}/${scan.total}` : `${scan.phase}…`;
    bar.classList.remove('hidden');
    bar.firstElementChild.style.width = `${pct}%`;
  } else {
    badge.textContent = `${s.albums} albums`;
    bar.classList.add('hidden');
  }
  const sub = document.getElementById('library-empty-subtitle');
  if (sub) {
    sub.textContent = scan.error
      ? `Scan failed: ${scan.error}`
      : scan.running ? 'Scanning your music folder…' : `Nothing found in ${s.music_dir}`;
  }
}

async function pollStatus() {
  try {
    const s = await apiGet('/api/status');
    _renderStatus(s);
    const scan = s.scan || {};
    // Reload albums when a scan finishes, or while the first scan fills an empty library
    if (scan.finished_at && scan.finished_at !== _lastScanFinished) {
      if (_lastScanFinished) await loadAlbums();
      _lastScanFinished = scan.finished_at;
    } else if (scan.running && albums.length !== s.albums) {
      await loadAlbums();
    }
    clearTimeout(_scanPoll);
    _scanPoll = setTimeout(pollStatus, scan.running ? 1500 : 15000);
  } catch (e) {
    document.getElementById('nav-badge').textContent = 'Offline';
    _scanPoll = setTimeout(pollStatus, 5000);
  }
}

async function startScan() {
  try {
    await apiPost('/api/scan');
    toast('Rescanning the library');
    setTimeout(pollStatus, 500);
  } catch (e) {
    toast('Could not start a scan', 'error');
  }
}

(async function init() {
  const startHash = location.hash;  // navigateTo() rewrites the hash; keep an #album/<id> link for after loading
  navigateTo('library');
  try {
    await loadAlbums();
  } catch (e) {
    document.getElementById('loading').classList.add('hidden');
    toast('Could not load the library', 'error');
  }
  initSeekBar();
  initVolumeWheel();
  Waveform.init();
  await pollPlayer();  // before opening an album, so it knows the selected device
  routeFromHash(startHash);  // after the list is loaded, so an #album/<id> link can page through it
  pollStatus();
})();
