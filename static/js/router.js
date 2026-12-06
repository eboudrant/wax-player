// ─────────────────────────────────────────────────────────────────
//  VIEW ROUTER (hash based, same pattern as More'Wax)
// ─────────────────────────────────────────────────────────────────
const VIEWS = ['library', 'stats', 'settings', 'album'];
let currentView = 'library';
const _viewScroll = {};  // where each view was scrolled to, so Back from an album lands where the owner was

function navigateTo(view) {
  if (!VIEWS.includes(view)) view = 'library';
  const leaving = currentView;
  if (leaving !== view) _viewScroll[leaving] = window.scrollY;
  currentView = view;
  VIEWS.forEach(v => document.getElementById(`view-${v}`)?.classList.toggle('hidden', v !== view));
  if (!location.hash.startsWith(`#${view}`)) history.replaceState(null, '', `#${view}`);
  const navView = view === 'album' ? 'library' : view;  // an album page belongs to the library
  document.querySelectorAll('.bottom-nav-item, .nav-link-top').forEach(a => {
    if (a.dataset.view) a.classList.toggle('active', a.dataset.view === navView);
  });
  if (view === 'stats') renderStats();
  if (view === 'settings') renderSettings();
  if (leaving !== view && view !== 'album') window.scrollTo(0, _viewScroll[view] || 0);
}

function routeFromHash(hash = location.hash) {
  const m = hash.match(/^#album\/(\d+)/);
  if (m) {
    openAlbumPage(Number(m[1]));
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
