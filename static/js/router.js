// ─────────────────────────────────────────────────────────────────
//  VIEW ROUTER (hash based, same pattern as More'Wax)
// ─────────────────────────────────────────────────────────────────
const VIEWS = ['library', 'stats', 'settings', 'album', 'playlist', 'podcast', 'compare'];
let currentView = 'library';
const _viewScroll = {};  // where each view was scrolled to, so Back from an album lands where the owner was

// the library keeps one scroll position per place (a genre, a folder, the track list)
const _scrollKey = view => (view === 'library' ? browseHash() : view);

function navigateTo(view) {
  if (!VIEWS.includes(view)) view = 'library';
  const leaving = currentView;
  if (leaving !== view) _viewScroll[_scrollKey(leaving)] = window.scrollY;
  const cover = leaving === 'album' && view === 'library' ? CoverFlight.pack() : null;
  currentView = view;
  document.body.dataset.page = view;
  VIEWS.forEach(v => document.getElementById(`view-${v}`)?.classList.toggle('hidden', v !== view));
  if (!location.hash.startsWith(`#${view}`)) history.replaceState(null, '', view === 'library' ? browseHash() : `#${view}`);
  const navView = ['album', 'playlist', 'podcast', 'compare'].includes(view) ? 'library' : view;  // these pages belong to the library
  document.querySelectorAll('.bottom-nav-item, .nav-link-top').forEach(a => {
    if (a.dataset.view) a.classList.toggle('active', a.dataset.view === navView);
  });
  if (view === 'library') _showTab();  // it could not be measured while another page was there
  if (view === 'stats') renderStats();
  if (view === 'settings' && leaving !== 'settings') renderSettings();  // a move between its pages (#settings/<page>) loads nothing again
  if (leaving !== view && !['album', 'playlist', 'podcast', 'compare'].includes(view)) window.scrollTo(0, _viewScroll[_scrollKey(view)] || 0);
  if (leaving !== 'library' && view === 'library' && browseMode === 'playlists') Playlists.draw();
  if (leaving !== 'library' && view === 'library' && browseMode === 'podcasts') Podcasts.draw();
  if (leaving !== 'library' && view === 'library' && browseMode === 'radio') Radio.draw();
  PageTitle.look();
  CoverFlight.home(cover);
  if (leaving === 'album' && view === 'library' && _currentAlbum) Keys.home(_currentAlbum.id);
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
  const two = hash.match(/^#compare\/(\d{1,12}),(\d{1,12})$/);
  if (two && two[1] !== two[2]) {
    Compare.show(Number(two[1]), Number(two[2]));
    return;
  }
  const p = hash.match(/^#playlist\/([\w-]{16,64})$/);
  if (p) {
    Playlists.show(p[1]);
    return;
  }
  const c = hash.match(/^#podcast\/([1-9]\d{0,14})$/);
  if (c && !Podcasts.off()) {
    Podcasts.show(Number(c[1]));
    return;
  }
  const [view, mode, ...rest] = (OUTSIDE && hash.startsWith('#settings') ? '#library' : hash).replace('#', '').split('/');
  if (view === 'library' && ((mode === 'podcasts' && Podcasts.off()) || (mode === 'radio' && Radio.off()))) history.replaceState(null, '', '#library');
  if (view === 'library') setBrowse(mode || 'albums', rest.length ? decodeURIComponent(rest.join('/')) : '');
  navigateTo(['playlist', 'podcast', 'compare'].includes(view) ? 'library' : view || 'library');  // one without a number
  if (view === 'settings') {
    if (mode && location.hash !== hash) history.replaceState(null, '', hash);  // navigateTo() kept only #settings: the page stays in the address
    SettingsNav.show(mode);
  }
}

window.addEventListener('hashchange', () => {
  AppModal.leave();  // Back on a phone, with a dialog open or the drawer over the whole page: not another page unseen behind it
  if (location.hash !== '#now' && queueIsOpen() && !window.matchMedia('(min-width: 1024px)').matches) closeQueue();
  routeFromHash();
});

/** A tap on the name: back to the top; there already, all the albums: no search, no Liked or tag button, nothing selected. The order stays. */
function _titleTap() {
  if (window.scrollY > 50) {
    window.scrollTo({ top: 0, behavior: motionOk() ? 'smooth' : 'auto' });
    return;
  }
  Selection.stop();
  clearFilter();
  clearChips();
  if (location.hash !== '#library') {
    if (currentView !== 'library') _viewScroll['#library'] = 0;
    location.hash = '#library';  // routeFromHash; Back returns here
  }
  window.scrollTo(0, 0);
}

Acts.add({ _titleTap });
