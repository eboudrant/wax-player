// ─────────────────────────────────────────────────────────────────
//  WHAT THE SERVER DOES WHILE A SCAN GOES ON, in words: in the top bar's badge, on a phone in a small line under the bar, and where an empty library
//  says why. With the mouse on the thin line, or a tap, also about how long it still takes, as measured here. Nothing of it for a scan of a moment,
//  as the hourly one is. When it is over it says that too, to whoever looked at it or saw a long one; why one broke off, always once.
//  From /api/status (init.js), which is asked more often while a scan goes on anyway.
// ─────────────────────────────────────────────────────────────────
const ScanSays = (() => {
  const MOMENT = 3000;  // ms that a scan goes on before anything is shown of it
  const MEASURED = 10000;  // ms and files before a time is said: the first files say little
  const FILES = 20;
  const LONG = 60;  // seconds: a scan that took so long tells its end by itself
  const STAYS = 6000;  // ms that the end is shown
  let from = null;  // { done, at }: where the reading was when this page first saw it
  let seen = null;  // the scan that goes on, by its start
  let ended = null;  // the end of the last one that this page knows of
  let since = 0;  // when this page first saw it
  let asked = false;  // somebody opened the words of this one
  let time = '';  // how long it still takes, while that is known
  let hides = 0;
  let broke = '';  // why the last one broke off: told once, not at each try

  const number = n => Number(n || 0).toLocaleString();
  const many = (n, one) => `${number(n)} ${one}${n === 1 ? '' : 's'}`;

  /** "about 12 minutes left", '' while nobody can know. `ms` for so many files read, and so many to go. */
  function left(ms, read, toGo) {
    if (ms < MEASURED || read < FILES) return '';
    const minutes = Math.ceil(ms / read * toGo / 60000);
    return minutes <= 1 ? 'less than a minute left' : minutes < 100 ? `about ${minutes} minutes left` : `about ${Math.round(minutes / 60)} hours left`;
  }

  function goes(scan, time = '') {
    if (scan.phase === 'reading tags') return `Reading your music: ${number(scan.done)} of ${many(scan.total, 'file')}${time && `, ${time}`}`;
    return { walking: 'Looking for new music', 'grouping albums': 'Sorting the albums', 'cover art': 'Getting the covers' }[scan.phase] || 'Looking through your music';
  }

  function over(scan, albums) {
    if (scan.phase === 'error') return scan.error ? `The scan stopped: ${scan.error}` : 'The scan stopped';
    return scan.error ? `The scan is done: ${many(albums, 'album')}. Something could not be read: see Settings, Folders and scans` : `Your music is up to date: ${many(albums, 'album')}`;
  }

  /** `short`: without the time, for the small line of a phone. */
  function _say(words, short = words) {
    const box = document.getElementById('scan-progress');
    box.setAttribute('aria-label', words);
    box.querySelector('.scan-say').textContent = words;
    box.querySelector('.scan-now').textContent = short;
  }

  function _open(on) {
    const box = document.getElementById('scan-progress');
    box.classList.toggle('on', on);
    box.setAttribute('aria-expanded', on);
  }

  function _hide() {
    clearTimeout(hides);
    hides = 0;
    _open(false);
    document.getElementById('scan-progress').classList.add('hidden');
  }

  /** In the middle of an empty library: the time on a line of its own. */
  const inFull = scan => [goes(scan), time && time[0].toUpperCase() + time.slice(1)].filter(Boolean).join('\n');

  /** What the badge says, '' when it is no matter of a scan. */
  const badge = s => (s.scan?.running && seen !== null && !document.getElementById('scan-progress').classList.contains('hidden') ? goes(s.scan) : '');

  /** At each answer of /api/status. */
  function seenStatus(s, now = performance.now()) {
    time = '';
    const scan = s.scan || {}, box = document.getElementById('scan-progress');
    if (scan.running) {
      if (hides) _hide();
      if (seen !== scan.started_at) { seen = scan.started_at; since = now; from = null; asked = false; document.getElementById('scan-over').textContent = ''; }
      if (scan.phase !== 'reading tags') from = null;
      else if (!from || scan.done < from.done) from = { done: scan.done, at: now };
      if (now - since < MOMENT) return;
      time = from ? left(now - from.at, scan.done - from.done, scan.total - scan.done) : '';
      _say(goes(scan, time), goes(scan));
      box.classList.remove('hidden');
      box.querySelector('.scan-bar').style.width = `${scan.total ? Math.round((scan.done / scan.total) * 100) : 0}%`;
      return;
    }
    const before = ended, why = scan.phase === 'error' ? scan.error || '?' : '';
    ended = scan.finished_at;
    // a folder that is not there ends a scan at once: nobody saw it go on
    if (seen === null && !(why && before !== null && before !== ended)) { if (!hides) _hide(); return; }
    const tells = (asked && seen !== null) || (why && why !== broke) || (!why && scan.finished_at - seen >= LONG);
    broke = why;
    seen = null;
    if (!tells) { _hide(); return; }
    const words = over(scan, s.albums);
    _say(words);
    document.getElementById('scan-over').textContent = words;
    box.querySelector('.scan-bar').style.width = '100%';
    box.classList.remove('hidden');
    _open(true);
    hides = setTimeout(_hide, STAYS);
  }

  function toggle() {
    const box = document.getElementById('scan-progress');
    if (hides) { _hide(); return; }
    asked = true;
    const on = !box.classList.contains('on');
    box.classList.toggle('shut', !on);  // the focus alone shows them too
    _open(on);
  }

  /** The server does not answer: what it did last is no news. It comes back with the next answer. */
  function away() {
    if (!hides) _hide();
  }

  /** Somebody asked for a scan: why it stops is told, also when it was told before. */
  function again() {
    broke = '';
  }

  if (typeof document !== 'undefined') {
    document.addEventListener('click', e => { if (!hides && !e.target.closest?.('#scan-progress')) _open(false); });
    document.addEventListener('keydown', e => {  // the keyboard's focus shows them too: closed until it comes back
      if (e.key !== 'Escape') return;
      _open(false);
      document.getElementById('scan-progress').classList.add('shut');
    });
    document.addEventListener('focusin', () => document.getElementById('scan-progress').classList.remove('shut'));
  }

  return { seenStatus, away, again, badge, inFull, toggle, goes, over, left };
})();

Acts.of('ScanSays', ScanSays, 'toggle');

if (typeof module !== 'undefined') module.exports = ScanSays;
