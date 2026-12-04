// ─────────────────────────────────────────────────────────────────
//  VIEW ROUTER (hash based, same pattern as More'Wax)
// ─────────────────────────────────────────────────────────────────
const VIEWS = ['library', 'stats', 'settings'];
let currentView = 'library';

function navigateTo(view) {
  if (!VIEWS.includes(view)) view = 'library';
  currentView = view;
  VIEWS.forEach(v => document.getElementById(`view-${v}`)?.classList.toggle('hidden', v !== view));
  if (!location.hash.startsWith(`#${view}`)) history.replaceState(null, '', `#${view}`);
  document.querySelectorAll('.bottom-nav-item, .nav-link-top').forEach(a => {
    if (a.dataset.view) a.classList.toggle('active', a.dataset.view === view);
  });
  if (view === 'stats') renderStats();
  if (view === 'settings') renderSettings();
}

function routeFromHash(hash = location.hash) {
  const m = hash.match(/^#album\/(\d+)/);
  if (m) {
    navigateTo('library');
    showAlbum(Number(m[1]));
    return;
  }
  navigateTo(hash.replace('#', '') || 'library');
}

window.addEventListener('hashchange', () => routeFromHash());

/** Title tap: scroll to top if scrolled, else go to the library. */
function _titleTap() {
  if (window.scrollY > 50) window.scrollTo({ top: 0, behavior: 'smooth' });
  else navigateTo('library');
}
