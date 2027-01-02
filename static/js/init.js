// ─────────────────────────────────────────────────────────────────
//  INIT: load the library, follow scan progress
// ─────────────────────────────────────────────────────────────────

let _scanPoll = null;
let _lastScanFinished = 0;
let _lastRegrouped = null;  // albums regrouped on the server (scanner.grouping_count)
let _lastArriving = null;   // the albums being copied to the music folder (scan.arriving), as JSON

function _renderStatus(s) {
  const badge = document.getElementById('nav-badge');
  const scan = s.scan || {};
  ScanSays.seenStatus(s);
  badge.textContent = ScanSays.badge(s) || say('count.albums', { n: s.albums });
  if (typeof renderSyncProgress === 'function') renderSyncProgress(s);
  lyricsScanned(!!scan.running, scan.finished_at);
  const sub = document.getElementById('library-empty-subtitle');
  if (sub) {
    const left = leftOutText(scan);
    if (scan.phase === 'error') sub.textContent = say('library.scan_failed', { error: scan.error });
    else if (scan.running) sub.textContent = ScanSays.inFull(scan);
    else sub.textContent = [left ? `${left}\n${say('library.reads')}` : say('library.nothing_in', { folder: s.music_dir }), scan.error].filter(Boolean).join('\n');  // a scan can end well and still have something to say
  }
}

// a re-sync: the scan, then the album info lookups, then the cover search (both in the background)
let _syncAskedAt = 0;  // a re-sync was just asked: the scan thread may not have started yet

function syncRunning(s) {
  return !!(s.scan?.running || s.box_sets?.running || s.album_info?.running || s.covers?.running) || Date.now() - _syncAskedAt < 5000;
}

function _seenCoverColors(level) {
  if (level === CoverColors.level()) return;
  CoverColors.setLevel(level);
  renderThemeSetting();
}

const STATUS_PATIENCE = 20000;  // ms: a line that went away unseen must not end the asking

async function pollStatus() {
  try {
    const choices = appearanceChoices, podcasts = Podcasts.changes(), radio = Radio.changes();
    const s = await apiGet('/api/status', STATUS_PATIENCE);
    const current = choices === appearanceChoices;  // not from before a choice made here meanwhile
    if (s.theme && current) WaxDesign.apply(s.theme);  // the theme of who listens here, chosen on any page (Settings > Appearance)
    if (s.meters && current) MeterFaces.setLook(s.meters);  // and the look of its meters, when it has two
    if (current) _seenCoverColors(s.cover_colors || 'off');  // and how much of the cover's colour the player takes
    Podcasts.here(s.podcasts, podcasts);
    Radio.here(s.radio, radio);
    Labels.seen(s.labels);
    Jam.seen(s.jam);
    _renderStatus(s);
    Profiles.seen(s);
    Updates.seen(s.version);
    const scan = s.scan || {};
    // Reload albums when a scan finishes, when albums were regrouped in the background (box sets found after the
    // scan), or while the first scan fills an empty library
    const finished = scan.finished_at && scan.finished_at !== _lastScanFinished;
    const regrouped = s.regrouped !== undefined && s.regrouped !== _lastRegrouped;
    if ((finished && _lastScanFinished) || (regrouped && _lastRegrouped !== null && !scan.running)) {
      await loadAlbums(regrouped);
    } else if (!_albumsLoaded || (scan.running && albums.length !== s.albums)) {  // the first answer was lost: again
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
    ScanSays.away();
    document.getElementById('nav-badge').textContent = say('library.offline');
    _scanPoll = setTimeout(pollStatus, 5000);
  }
}

function rescan() { startScan().then(renderSettings); }

async function startScan() {
  try {
    ScanSays.again();
    await apiPost('/api/scan');
    _syncAskedAt = Date.now();
    toast(say('library.resyncing'));
    setTimeout(pollStatus, 500);
  } catch (e) {
    toast(say('library.no_scan'), 'error');
  }
}

// ── wax-player opens with the player minimized: the bar only, no Now Playing screen, no drawer ──
const REOPENED_AFTER = 10 * 60 * 1000;  // left for less: a look at something else, the page stays as it was
let _leftAt = 0;

/** Where a page starts: the place in its address, but never the Now Playing screen, unless the address is the stand's. */
function startPlace(hash) {
  if (NowPlaying.isStand() && (!hash || hash === '#now')) return '#now';
  return hash === '#now' ? '#library' : hash;
}

// a page left for a while and come back to (a Home Screen app is rarely started anew) is opened again too
document.addEventListener('visibilitychange', () => {
  if (document.hidden) { _leftAt = Date.now(); return; }
  if (!_leftAt || Date.now() - _leftAt < REOPENED_AFTER) return;
  closeQueue();
  if (!NowPlaying.isStand()) NowPlaying.close();
});

(async function init() {
  const startHash = startPlace(location.hash);  // navigateTo() rewrites the hash; keep an #album/<id> link for after loading
  if (OUTSIDE) Profiles.signedIn();
  const room = Rooms.asOpened();  // asked while the library loads
  const order = Order.load();
  navigateTo('library');
  const shownHash = location.hash;
  try {
    await loadAlbums();
  } catch (e) {
    document.getElementById('loading').classList.add('hidden');
    toast(say('library.not_loaded'), 'error');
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
  await room;
  await pollPlayer();  // before opening an album, so it knows the selected device
  await maybeShowSetup();  // first launch: the setup wizard covers the page until it is done
  // after the list is loaded, so an #album/<id> link can page through it; a place opened while it loaded is kept
  if (!startHash) await Promise.race([order, new Promise(done => setTimeout(done, 1500))]);  // at once, mostly: it was asked at the beginning
  let begins = startHash || Order.start();  // the first tab in this profile's order
  const podcasts = /^#(podcast\/|library\/(podcasts|radio))/.test(begins);
  if (podcasts) await pollStatus();  // whether there are any here, before their place is shown
  if (podcasts && !startHash && (begins === browseHash('podcasts', '') ? Podcasts.off() : Radio.off())) begins = Order.start(Podcasts.off() && Radio.off() ? 'podcasts radio' : Podcasts.off() ? 'podcasts' : 'radio');
  routeFromHash(location.hash === shownHash ? begins : location.hash);
  if (!podcasts) pollStatus();
  if (!OUTSIDE) Updates.init();  // a new version: its card; an update that just happened: how it went
})();

// An iPhone enlarges the page when a field with small letters is tapped, and leaves it so: what is on the right is gone. Not with a largest scale said,
// and two fingers enlarge it there all the same. Only there: elsewhere it would take that away
if ('standalone' in navigator) document.querySelector('meta[name="viewport"]').content += ', maximum-scale=1';

Acts.add({ rescan });
