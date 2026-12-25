// ─────────────────────────────────────────────────────────────────
//  COVER FLIGHT: an album opened from the library: its cover grows from the wall into its place on the page, and shrinks back
//  into the wall on the way out. The real covers move, from where the other one was: nothing is copied. Without a cover on
//  screen at either end (a list, a link, a wall scrolled away) the page only fades in.
// ─────────────────────────────────────────────────────────────────
const CoverFlight = (() => {
  const MS = 340;
  const LATE = 500;  // ms: a page that took longer to answer has no cover flying in after the fact
  const EASE = 'cubic-bezier(0.22, 0.8, 0.3, 1)';
  let took = null;  // { id, rect, at }: the cover the page now opening came from

  /** Where an element is, when any of it can be seen. */
  function _seen(el) {
    const r = el?.getBoundingClientRect();
    return r?.width && r.bottom > 0 && r.top < innerHeight ? r : null;
  }

  const _card = id => document.querySelector(`#library-grid [data-album-id="${Number(id)}"]`);
  const _picture = card => (card?.classList.contains('wall-card') ? card : card?.querySelector('.select-on'));
  const _cover = () => document.querySelector('#detail-body .album-cover');

  function _fly(el, from) {
    const to = el.getBoundingClientRect();
    if (!to.width || !to.height) return;
    el.classList.add('cover-flies');
    const a = el.animate([
      { transformOrigin: '0 0', transform: `translate(${from.left - to.left}px, ${from.top - to.top}px) scale(${from.width / to.width}, ${from.height / to.height})` },
      { transformOrigin: '0 0', transform: 'none' },
    ], { duration: MS, easing: EASE });
    a.onfinish = a.oncancel = () => el.classList.remove('cover-flies');
  }

  /** An album's page is about to open: where its cover is on the wall. Before the wall is hidden. */
  function leave(id) {
    const rect = currentView === 'library' && _seen(_picture(_card(id)));
    took = { id, rect, at: performance.now() };
  }

  /** The album's page is drawn, at the top. */
  function land(id) {
    const t = took;
    took = null;
    if (!t || t.id !== id || !motionOk()) return;
    const cover = _cover();
    const flies = t.rect && performance.now() - t.at < LATE && cover;
    if (flies) {
      const small = _picture(_card(id))?.querySelector('img')?.currentSrc;
      if (small) cover.style.background = `center / cover url("${small}")`;  // until the large one is in
      _fly(cover, t.rect);
    }
    const fade = flies ? document.querySelectorAll('#detail-body > :not(.album-top), .album-top > :not(.album-top-cover)') : [document.getElementById('detail-body')];
    for (const el of fade) el.animate([{ opacity: 0 }, { opacity: 1 }], { duration: MS, easing: 'ease-out' });
  }

  /** From the album's page back to the library: where its cover is, before the page is hidden; null when it cannot be seen. */
  const pack = () => (motionOk() && _currentAlbum ? { id: _currentAlbum.id, rect: _seen(_cover()) } : null);

  /** The wall is back, scrolled to where it was. */
  function home(from) {
    const el = from?.rect && _picture(_card(from.id));
    if (_seen(el)) _fly(el, from.rect);
  }

  return { leave, land, pack, home };
})();
