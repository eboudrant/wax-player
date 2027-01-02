// ─────────────────────────────────────────────────────────────────
//  THE TITLE of the browser's tab: what the page shows, then the app's name ("Stats · Wax Player"). A screen reader says it first, and a tab and the
//  browser's history are found by it. An album, a playlist, a podcast, a genre: the name that its page has at its top (data-page-name).
// ─────────────────────────────────────────────────────────────────

const PageTitle = (() => {
  const APP = document.title;  // in the demo with a word before it (demo/build.py), which stays first
  let asked = 0;

  function _name() {
    if (NowPlaying.isOpen()) return 'Now Playing';
    if (currentView === 'stats') return say('stats.stats');
    if (currentView === 'settings') return SettingsNav.name();
    const top = () => document.querySelector(`#view-${currentView} [data-page-name]`)?.textContent.trim();
    if (currentView !== 'library') return top() || '';
    return (browseValue && top()) || document.querySelector(`#browse-tabs [data-mode="${browseMode}"]`)?.textContent || '';
  }

  function _show() {
    asked = 0;
    const name = _name();
    const title = name ? APP.replace(/[^·]*$/, app => ` ${name} · ${app.trim()}`).trim() : APP;
    if (document.title !== title) document.title = title;
  }

  /** Another page, or its name came or changed. Once for all that happens in one go. */
  function look() {
    if (!asked) asked = setTimeout(_show, 0);
  }

  const eyes = new MutationObserver(look);
  for (const v of ['library', 'album', 'playlist', 'podcast', 'compare']) eyes.observe(document.getElementById(`view-${v}`), { childList: true, subtree: true });

  return { look };
})();
