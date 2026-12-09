// ─────────────────────────────────────────────────────────────────
//  HELPERS
// ─────────────────────────────────────────────────────────────────

function esc(str) {
  if (str === null || str === undefined) return '';
  return String(str)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;')
    .replace(/>/g, '&gt;').replace(/"/g, '&quot;');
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

/** A notification toast: a cover, a label, two lines and buttons ([label, icon, fn]); 30 s, swiped away (toasts.js). */
function actionToast({ cover = '', label = '', text, sub = '', actions = [], key = '' }) {
  return Toasts.show({ cover, label, text, sub, actions, key, kind: 'notify' });
}

/** A line of feedback: info and success 4 s, an error 8 s (toasts.js). */
function toast(msg, type = '') {
  return Toasts.show({ text: String(msg), kind: type === 'error' ? 'error' : type === 'success' ? 'success' : 'info' });
}

// ── full screen: the whole app (a tablet on a stand), from the top bar or the Now Playing screen; it stays on from page to
// page (one page, routes in the address). Safari on iPad has the prefixed version; an iPhone has none: no button there.

const FullScreen = (() => {
  const d = document;
  const enabled = () => !!(d.fullscreenEnabled || d.webkitFullscreenEnabled);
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
  if (d.readyState === 'loading') d.addEventListener('DOMContentLoaded', sync);
  else sync();
  return { toggle, sync, active, enabled };
})();

function toggleFullscreen() { FullScreen.toggle(); }
