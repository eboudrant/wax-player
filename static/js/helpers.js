// ─────────────────────────────────────────────────────────────────
//  HELPERS
// ─────────────────────────────────────────────────────────────────

function esc(str) {
  if (str === null || str === undefined) return '';
  return String(str)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;')
    .replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}

/** The title of a card or a row that a click acts on: its button for the keyboard and for screen readers (keys.js). `name`: what is said,
 *  when the title alone is too little. */
const rowKey = (name = '') => `data-act="row" role="button" tabindex="0"${name ? ` aria-label="${esc(name)}"` : ''}`;

/** Puts `text` in the clipboard, after a click. true when it is there. Browsers keep navigator.clipboard for https and localhost, and at home the page
 *  is plain http: there the older way, from a field that nobody sees. */
async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch (e) { /* the older way */ }
  const before = document.activeElement, ring = !!before?.matches(':focus-visible');
  const field = document.createElement('textarea');
  field.value = text;
  field.readOnly = true;  // no keyboard on a phone
  field.setAttribute('aria-hidden', 'true');
  field.style.cssText = 'position: fixed; top: 0; left: 0; opacity: 0; font-size: 16px';  // 16px: an iPhone zooms in on less
  document.body.append(field);
  field.focus({ preventScroll: true });
  field.select();
  field.setSelectionRange(0, text.length);  // an iPhone wants it said this way
  let done = false;
  try { done = document.execCommand('copy'); } catch (e) { /* not in this browser */ }
  field.remove();
  before?.focus({ preventScroll: true, focusVisible: ring });  // no ring after a click of the mouse
  return done;
}

/** 245.3 -> "4:05", 4000 -> "1:06:40" */
function fmtDuration(sec) {
  sec = Math.round(sec || 0);
  const h = Math.floor(sec / 3600);
  const m = Math.floor((sec % 3600) / 60);
  const s = String(sec % 60).padStart(2, '0');
  return h ? `${h}:${String(m).padStart(2, '0')}:${s}` : `${m}:${s}`;
}

/** Album length in words: "52 min", "1 h 17 min" */
function fmtLength(sec) {
  const min = Math.round((sec || 0) / 60);
  return min >= 60 ? `${Math.floor(min / 60)} h ${min % 60} min` : `${min} min`;
}

function artUrl(album, size = 300) {
  return album.art_hash ? `/art/${album.art_hash}-${size}.jpg` : '';
}

/** A notice: a cover (else a sign), its words, a small line of `label` and `sub`, one button (`action`: [name, fn]); 30 s, or 8 with `kind` done (toasts.js). */
function actionToast({ kind = 'notify', ...what }) {
  return Toasts.show({ ...what, kind });
}

/** A line of feedback: info and success 4 s, an error 8 s (toasts.js). */
function toast(msg, type = '') {
  return Toasts.show({ text: String(msg), kind: type === 'error' ? 'error' : type === 'success' ? 'success' : 'info' });
}

/** Draws a list that scrolls again: the row at its top (`data-entry`) stays where it was, also when rows above it came or went; when it went
 *  itself, the next one. A list at its top stays there. False when none of its rows is left: it is another list. */
function holdPlace(list, draw) {
  const rows = () => [...list.querySelectorAll('[data-entry]')].filter(r => r.dataset.entry);
  const edge = list.getBoundingClientRect().top;
  const seen = [];
  if (list.scrollTop > 8) {
    for (const r of rows()) {
      const b = r.getBoundingClientRect();
      if (b.bottom > edge) seen.push([r.dataset.entry, b.top]);
    }
  }
  draw();
  if (!seen.length) return true;
  const now = new Map(rows().map(r => [r.dataset.entry, r]));
  const [entry, was] = seen.find(([e]) => now.has(e)) || [];
  if (entry) list.scrollTop += now.get(entry).getBoundingClientRect().top - was;
  return !!entry;
}

/** Movement on the page: none where the device asks for less of it. */
function motionOk() { return !window.matchMedia?.('(prefers-reduced-motion: reduce)').matches; }

/**
 * Where the played part of a seek bar `w` CSS pixels wide ends, in steps of what is drawn: whole pixels of the screen, or
 * eighths of one, so that it glides (a short track, a wide bar) without drawing when nothing moved. -1: no duration.
 */
function playedEdge(pos, dur, w) {
  return dur ? Math.round(Math.min(1, pos / dur) * w * (window.devicePixelRatio || 1) * (motionOk() ? 8 : 1)) : -1;
}

// ── full screen: the whole app (a tablet on a stand), from the top bar or the Now Playing screen; it stays on from page to
// page (one page, routes in the address). Safari on iPad has the prefixed version; an iPhone has none: no button there.
// Opened from the Home Screen (manifest.webmanifest) the app has no browser bars at all: no button either.

const FullScreen = (() => {
  const d = document;
  const homeScreen = () => !!(navigator.standalone || window.matchMedia?.('(display-mode: standalone)').matches);
  const enabled = () => !homeScreen() && !!(d.fullscreenEnabled || d.webkitFullscreenEnabled);
  const active = () => !!(d.fullscreenElement || d.webkitFullscreenElement);
  const failed = () => toast('Full screen is not available here');

  function toggle() {
    const root = d.documentElement;
    if (active()) {
      Promise.resolve((d.exitFullscreen || d.webkitExitFullscreen)?.call(d)).catch(() => {});
      return;
    }
    const ask = root.requestFullscreen || root.webkitRequestFullscreen;
    if (!ask) return failed();
    Promise.resolve(ask.call(root)).catch(failed);
  }

  /** Every full-screen button ([data-fullscreen]): shown where the browser can, its icon and label for the state. */
  function sync() {
    const on = active();
    for (const b of d.querySelectorAll('[data-fullscreen]')) {
      b.classList.toggle('hidden', !enabled());
      b.setAttribute('aria-pressed', String(on));
      b.title = on ? 'Exit full screen' : 'Full screen';
      b.setAttribute('aria-label', b.title);
      const icon = b.querySelector('i');
      if (icon) icon.className = `bi ${on ? 'bi-fullscreen-exit' : 'bi-fullscreen'}`;
    }
  }

  d.addEventListener('fullscreenchange', sync);
  d.addEventListener('webkitfullscreenchange', sync);

  // Safari on iPad leaves full screen on a pull down at the top of the page: the button is the way out. A pull down
  // where nothing above can scroll up is held (a list still scrolls, a slider still slides).
  let start = null;
  const canScrollUp = el => {
    for (; el && el !== d.documentElement; el = el.parentElement) if (el.scrollTop > 0) return true;
    return window.scrollY > 0;
  };
  d.addEventListener('touchstart', e => { start = active() && e.touches.length === 1 ? { x: e.touches[0].clientX, y: e.touches[0].clientY } : null; }, { passive: true });
  d.addEventListener('touchmove', e => {
    if (!start || !active() || e.touches.length !== 1) return;
    const dy = e.touches[0].clientY - start.y;
    if (dy > 0 && dy > Math.abs(e.touches[0].clientX - start.x) && !canScrollUp(e.target)) e.preventDefault();
  }, { passive: false });
  if (d.readyState === 'loading') d.addEventListener('DOMContentLoaded', sync);
  else sync();
  return { toggle, sync, active, enabled };
})();

function toggleFullscreen() { FullScreen.toggle(); }

/** A button of ours for the file field beside it, which looks different in each browser and stays hidden. */
function pressFileField(button) { button.parentElement.querySelector('input[type="file"]').click(); }

// A picture that does not come, by its data-broken. It happens by itself, so it is no act of the page (acts.js) but one of these.
const BROKEN = {
  hide: img => { img.style.display = 'none'; },
  record: img => { img.parentElement.innerHTML = '<i class="bi bi-vinyl text-3xl text-outline-v"></i>'; },
  playing: img => { img.outerHTML = `<i class="bi bi-vinyl ${img.closest('#np-art') ? 'text-xl ' : ''}text-outline-v"></i>`; },
  choice: img => img.closest('.cover-choice').remove(),
};
document.addEventListener('error', e => { const what = e.target.dataset?.broken; if (what && Object.hasOwn(BROKEN, what)) BROKEN[what](e.target); }, true);

/** An hour that is typed changes with each digit, a slider with each arrow key: saved once it stays as it is, is left, or the page goes.
 *  An hour half typed is empty: not saved. The page may draw the field anew meanwhile: `save` looks whether it `isConnected` still. */
function saveSoon(input, save) {
  clearTimeout(_savedSoon.get(input)?.timer);
  _savedSoon.set(input, { save, timer: setTimeout(() => _saveNow(input), 800) });
  input.onblur = () => _saveNow(input);
}

const _savedSoon = new Map();  // input -> what waits for it

function _saveNow(input) {
  const waits = _savedSoon.get(input);
  if (!waits) return;
  clearTimeout(waits.timer);
  if (!input.value && document.activeElement === input) return;  // emptied to type another one
  _savedSoon.delete(input);
  if (!input.value) input.value = input.defaultValue;  // left empty: what is saved
  else {
    input.defaultValue = input.value;
    waits.save(input);
  }
}

const _saveAllNow = () => { for (const input of [..._savedSoon.keys()]) _saveNow(input); };
window.addEventListener('pagehide', _saveAllNow);
document.addEventListener('visibilitychange', () => { if (document.hidden) _saveAllNow(); });  // a phone may never say more than this

Acts.add({ pressFileField, toggleFullscreen });
