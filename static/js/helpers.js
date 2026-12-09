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
