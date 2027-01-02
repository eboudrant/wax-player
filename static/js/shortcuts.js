// ─────────────────────────────────────────────────────────────────
//  SHORTCUTS: the ... menu of the top bar and of the Now Playing screen: what the page shows can do first, then what is
//  wanted from anywhere. Each item is another way to something that has its own place.
// ─────────────────────────────────────────────────────────────────
const Shortcuts = (() => {
  const FULL_SCREEN_BUTTON = 480;  // px: as in styles.css, [data-fullscreen]
  const nameOf = (list, id) => list.find(x => x.id === id)?.name || '';
  const home = items => (OUTSIDE ? [] : items);  // what is not there outside (api.js)
  const themes = () => WaxDesign.themes.map(t => ({ name: t.name, on: t.id === WaxDesign.theme(), run: () => setTheme({ value: t.id }) }));
  const sizes = () => WaxDesign.textSizes.map(t => ({ name: t.name, on: t.id === WaxDesign.textSize(), run: () => WaxDesign.setTextSize(t.id) }));

  /** Full screen has no button of its own on a phone: it is here. */
  function _fullScreen() {
    if (!FullScreen.enabled() || window.innerWidth >= FULL_SCREEN_BUTTON) return [];
    const on = FullScreen.active();
    return [{ name: on ? 'Exit full screen' : 'Full screen', icon: on ? 'bi-fullscreen-exit' : 'bi-fullscreen', run: () => FullScreen.toggle() }];
  }
  function _look() {
    return [
      ...home([{ name: 'Theme', icon: 'bi-palette', says: nameOf(WaxDesign.themes, WaxDesign.theme()), list: themes }]),
      { name: 'Text size', icon: 'bi-fonts', says: nameOf(WaxDesign.textSizes, WaxDesign.textSize()), list: sizes },
      ...(Sleep.choices().length ? [{ name: say('sleep.timer'), icon: 'bi-moon-stars', says: Sleep.says(), list: Sleep.choices }] : []),
      ..._fullScreen(),
    ];
  }

  /** What the page shown can do. */
  function _here() {
    if (!OUTSIDE && currentView === 'library' && document.querySelector('#library-grid [data-album-id]')) {
      return [{ name: Selection.active() ? 'Stop selecting' : 'Select albums', icon: 'bi-check2-square', run: () => Selection.toggleMode() }];
    }
    const a = currentView === 'album' ? _currentAlbum : null;
    if (!a) return [];
    return [
      { name: 'Play next', icon: 'bi-arrow-return-right', run: () => queueAlbum(a.id, 'next') },
      { name: 'Add to queue', icon: 'bi-plus-lg', run: () => queueAlbum(a.id, 'end') },
      ...Playlists.forAdding(() => Playlists.addAlbum(a.id)),
      ...home([a.set ? { name: 'Edit set', icon: 'bi-collection', run: () => AlbumSets.open([a.id]) } : { name: 'Edit details', icon: 'bi-pencil', run: () => AlbumEdit.open() }]),
      ...(a.set ? [] : home( [{ name: 'Change cover', icon: 'bi-image', run: () => openCoverPicker() }])),
      // the button of the top bar is not on this page
      ...home([{ name: 'Choose a device', icon: 'bi-speaker', says: playerState?.renderer?.name || '', run: () => openRendererPicker() }]),
    ];
  }

  function page() {
    const here = _here();
    return [
      ...here, ...(here.length ? [{ line: true }] : []),
      ..._look(),
      ...home([{ line: true }, { name: 'Rescan the library', icon: 'bi-arrow-repeat', run: () => startScan() }]),
      ...(Admins.ok() ? [{ name: 'Check for updates', icon: 'bi-cloud-arrow-down', run: () => Updates.checkFromMenu() }] : []),
    ];
  }

  function player() {
    const t = playerState?.track, id = t?.album_id > 0 && t.album_id < 1e12 && t.album_id, podcast = isEpisode(t) && Podcasts.follows(t.podcast) && t.podcast;
    return [...(podcast ? [{ name: 'Go to the podcast', icon: 'bi-mic', run: () => Podcasts.open(podcast, t.id) }, { line: true }] : []), ...(id ? [{ name: 'Go to the album', icon: 'bi-vinyl', run: () => showAlbum(id, t.id) }, { line: true }] : []), ..._look()];
  }

  return {
    page: el => PopMenu.toggle(el, 'page', page),
    player: el => PopMenu.toggle(el, 'player', player),
  };
})();

Acts.of('Shortcuts', Shortcuts, 'page player');
