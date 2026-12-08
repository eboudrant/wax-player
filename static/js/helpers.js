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

/** A toast with a cover, two lines and buttons; it stays 8 s (longer while the pointer is on it) or until closed. */
function actionToast({ cover = '', label = '', text, sub = '', actions = [] }) {
  const el = document.createElement('div');
  el.className = 'app-toast action-toast';
  el.setAttribute('role', 'status');
  el.innerHTML = `
    ${cover ? `<img src="${esc(cover)}" alt="" class="action-toast-cover">` : '<i class="bi bi-vinyl action-toast-cover action-toast-icon"></i>'}
    <div class="action-toast-text">${label ? `<p class="action-toast-label">${esc(label)}</p>` : ''}<p class="action-toast-title">${esc(text)}</p>${sub ? `<p class="action-toast-sub">${esc(sub)}</p>` : ''}</div>
    <div class="action-toast-actions">
      ${actions.map(([label, icon], i) => `<button class="action-toast-btn ${i === actions.length - 1 ? 'primary' : ''}" data-i="${i}"><i class="bi ${icon}"></i> ${esc(label)}</button>`).join('')}
      <button class="action-toast-close" aria-label="Close"><i class="bi bi-x-lg"></i></button>
    </div>`;
  let timer = 0;
  const close = () => { clearTimeout(timer); el.classList.add('closing'); el.style.opacity = '0'; setTimeout(() => el.remove(), 300); };
  const arm = () => { clearTimeout(timer); timer = setTimeout(close, 8000); };
  el.querySelector('.action-toast-close').onclick = close;
  el.querySelectorAll('[data-i]').forEach(b => { b.onclick = () => { actions[Number(b.dataset.i)][2](); close(); }; });
  el.addEventListener('mouseenter', () => clearTimeout(timer));
  el.addEventListener('mouseleave', arm);
  document.getElementById('toast-container').appendChild(el);
  arm();
  return el;
}

function toast(msg, type = '') {
  const el = document.createElement('div');
  el.className = `app-toast ${type}`;
  el.textContent = msg;
  document.getElementById('toast-container').appendChild(el);
  setTimeout(() => { el.style.opacity = '0'; setTimeout(() => el.remove(), 300); }, 3200);
}
