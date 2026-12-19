// ─────────────────────────────────────────────────────────────────
//  INIT: load the library, follow scan progress
// ─────────────────────────────────────────────────────────────────

let _scanPoll = null;
let _lastScanFinished = 0;
let _lastRegrouped = null;  // albums regrouped on the server (scanner.grouping_count)
let _lastArriving = null;   // the albums being copied to the music folder (scan.arriving), as JSON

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
  if (typeof renderSyncProgress === 'function') renderSyncProgress(s);
  const sub = document.getElementById('library-empty-subtitle');
  if (sub) {
    sub.textContent = scan.error
      ? `Scan failed: ${scan.error}`
      : scan.running ? 'Scanning your music folder…' : `Nothing found in ${s.music_dir}`;
  }
}

// a re-sync: the scan, then the album info lookups, then the cover search (both in the background)
let _syncAskedAt = 0;  // a re-sync was just asked: the scan thread may not have started yet

function syncRunning(s) {
  return !!(s.scan?.running || s.box_sets?.running || s.album_info?.running || s.covers?.running) || Date.now() - _syncAskedAt < 5000;
}

async function pollStatus() {
  try {
    const s = await apiGet('/api/status');
    if (s.theme) WaxDesign.apply(s.theme);  // the app's theme, chosen on any page (Settings > Appearance)
    _renderStatus(s);
    const scan = s.scan || {};
    // Reload albums when a scan finishes, when albums were regrouped in the background (box sets found after the
    // scan), or while the first scan fills an empty library
    const finished = scan.finished_at && scan.finished_at !== _lastScanFinished;
    const regrouped = s.regrouped !== undefined && s.regrouped !== _lastRegrouped;
    if ((finished && _lastScanFinished) || (regrouped && _lastRegrouped !== null && !scan.running)) {
      await loadAlbums();
    } else if (scan.running && albums.length !== s.albums) {
      await loadAlbums();
    }
    if (finished) _lastScanFinished = scan.finished_at;
    if (regrouped && !scan.running) _lastRegrouped = s.regrouped;
    // new music arriving: the open album page shows its tracks so far, and the status is asked for more often
    const arriving = scan.arriving?.albums || [];
    const arrivingJson = JSON.stringify(arriving);
    if (_lastArriving !== null && (regrouped || arrivingJson !== _lastArriving)) refreshArrivingAlbum([...arriving, ...JSON.parse(_lastArriving)]);
    _lastArriving = arrivingJson;
    clearTimeout(_scanPoll);
    _scanPoll = setTimeout(pollStatus, syncRunning(s) ? 1500 : arriving.length ? 5000 : 15000);
  } catch (e) {
    document.getElementById('nav-badge').textContent = 'Offline';
    _scanPoll = setTimeout(pollStatus, 5000);
  }
}

async function startScan() {
  try {
    await apiPost('/api/scan');
    _syncAskedAt = Date.now();
    toast('Re-syncing the library');
    setTimeout(pollStatus, 500);
  } catch (e) {
    toast('Could not start a scan', 'error');
  }
}

(async function init() {
  const startHash = location.hash;  // navigateTo() rewrites the hash; keep an #album/<id> link for after loading
  navigateTo('library');
  const shownHash = location.hash;
  try {
    await loadAlbums();
  } catch (e) {
    document.getElementById('loading').classList.add('hidden');
    toast('Could not load the library', 'error');
  }
  initSeekBar();
  initVolumeWheel();
  attachTouchVolume(document.getElementById('np-volume'), document.getElementById('np-volume-wrap'));  // the bar: the slider and its icon
  Waveform.init();
  NowPlaying.init();
  Calibration.init();
  AlbumSets.init();
  AlbumEdit.init();
  Selection.init();
  await pollPlayer();  // before opening an album, so it knows the selected device
  await maybeShowSetup();  // first launch: the setup wizard covers the page until it is done
  // after the list is loaded, so an #album/<id> link can page through it; a place opened while it loaded is kept
  routeFromHash(location.hash === shownHash ? startHash : location.hash);
  pollStatus();
  Updates.init();  // a new version: its card; an update that just happened: how it went
})();
