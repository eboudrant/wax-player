// ─────────────────────────────────────────────────────────────────
//  WHAT THE THIN LINE UNDER THE TOP BAR MEANS: a scan goes on. With the mouse on it, or a tap, it says so in words: which part, how far, and about
//  how long it still takes, as measured here. When it is over it says that too, to whoever looked at it or saw a long one; why one broke off, always once.
//  From /api/status (init.js), which is asked more often while a scan goes on anyway.
// ─────────────────────────────────────────────────────────────────
const ScanSays = (() => {
  const MEASURED = 10000;  // ms and files before a time is said: the first files say little
  const FILES = 20;
  const LONG = 60;  // seconds: a scan that took so long tells its end by itself
  const STAYS = 6000;  // ms that the end is shown
  let from = null;  // { done, at }: where the reading was when this page first saw it
  let seen = null;  // the scan that goes on, by its start
  let asked = false;  // somebody opened the words of this one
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
    return { walking: 'Looking for music in your folders', 'grouping albums': 'Putting the songs into albums', 'cover art': 'Looking at the covers in your folders' }[scan.phase] || 'Looking through your music';
  }

  function over(scan, albums) {
    if (scan.phase === 'error') return `The scan broke off: ${scan.error || 'no reason was given'}`;
    return scan.error ? `The scan is done: ${many(albums, 'album')}. Something could not be read: see Settings, Folders and scans` : `Your music is up to date: ${many(albums, 'album')}`;
  }

  function _say(words) {
    const box = document.getElementById('scan-progress');
    box.setAttribute('aria-label', words);
    box.querySelector('.scan-say').textContent = words;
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

  /** At each answer of /api/status. */
  function seenStatus(s, now = performance.now()) {
    const scan = s.scan || {}, box = document.getElementById('scan-progress');
    if (scan.running) {
      if (hides) _hide();
      if (seen !== scan.started_at) { seen = scan.started_at; from = null; asked = false; document.getElementById('scan-over').textContent = ''; }
      if (scan.phase !== 'reading tags') from = null;
      else if (!from || scan.done < from.done) from = { done: scan.done, at: now };
      _say(goes(scan, from ? left(now - from.at, scan.done - from.done, scan.total - scan.done) : ''));
      box.classList.remove('hidden');
      box.querySelector('.scan-bar').style.width = `${scan.total ? Math.round((scan.done / scan.total) * 100) : 0}%`;
      return;
    }
    if (seen === null) { if (!hides) _hide(); return; }
    const why = scan.phase === 'error' ? scan.error || '?' : '';
    const tells = asked || (why && why !== broke) || (!why && scan.finished_at - seen >= LONG);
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
    box.classList.remove('shut');
    _open(!box.classList.contains('on'));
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

  return { seenStatus, toggle, goes, over, left };
})();

Acts.of('ScanSays', ScanSays, 'toggle');

if (typeof module !== 'undefined') module.exports = ScanSays;
