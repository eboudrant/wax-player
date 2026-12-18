// ─────────────────────────────────────────────────────────────────
//  VIEW ROUTER (hash based, same pattern as More'Wax)
// ─────────────────────────────────────────────────────────────────
const VIEWS = ['library', 'stats', 'settings', 'album'];
let currentView = 'library';
const _viewScroll = {};  // where each view was scrolled to, so Back from an album lands where the owner was

// the library keeps one scroll position per place (a genre, a folder, the track list)
const _scrollKey = view => (view === 'library' ? browseHash() : view);

function navigateTo(view) {
  if (!VIEWS.includes(view)) view = 'library';
  const leaving = currentView;
  if (leaving !== view) _viewScroll[_scrollKey(leaving)] = window.scrollY;
  currentView = view;
  VIEWS.forEach(v => document.getElementById(`view-${v}`)?.classList.toggle('hidden', v !== view));
  if (!location.hash.startsWith(`#${view}`)) history.replaceState(null, '', view === 'library' ? browseHash() : `#${view}`);
  const navView = view === 'album' ? 'library' : view;  // an album page belongs to the library
  document.querySelectorAll('.bottom-nav-item, .nav-link-top').forEach(a => {
    if (a.dataset.view) a.classList.toggle('active', a.dataset.view === navView);
  });
  if (view === 'stats') renderStats();
  if (view === 'settings' && leaving !== 'settings') renderSettings();  // a move between its pages (#settings/<page>) loads nothing again
  if (leaving !== view && view !== 'album') window.scrollTo(0, _viewScroll[_scrollKey(view)] || 0);
}

function routeFromHash(hash = location.hash) {
  if (hash === '#now') {  // the Now Playing screen opens over the view below it
    if (location.hash !== '#now') history.replaceState(null, '', '#now');  // startup set #library
    NowPlaying.show();
    return;
  }
  NowPlaying.hide();
  const m = hash.match(/^#album\/(\d+)/);
  if (m) {
    openAlbumPage(Number(m[1]));
    return;
  }
  const [view, mode, ...rest] = hash.replace('#', '').split('/');
  if (view === 'library') setBrowse(mode || 'albums', rest.length ? decodeURIComponent(rest.join('/')) : '');
  navigateTo(view || 'library');
  if (view === 'settings') {
    if (mode && location.hash !== hash) history.replaceState(null, '', hash);  // navigateTo() kept only #settings: the page stays in the address
    SettingsNav.show(mode);
  }
}

window.addEventListener('hashchange', () => routeFromHash());

/** Title tap: scroll to top if scrolled, else go to the library. */
function _titleTap() {
  if (window.scrollY > 50) window.scrollTo({ top: 0, behavior: 'smooth' });
  else navigateTo('library');
}
