// ─────────────────────────────────────────────────────────────────
//  LINE DRAG: a line of a list is lifted by its handle (six dots) and dragged up or down; the others make room, and the page scrolls along
//  near its edges. Used by a playlist and by Settings > Profiles. What a new order means, and the arrow keys on the handle, are the list's own.
//
//    const drag = LineDrag(box, { line: '.pl-line', handle: '.pl-handle', moved: (from, to) => …, stayed: () => … });
//    drag.on()      a line is held: do not draw the list again
//    drag.cancel()  let it go, where it was
// ─────────────────────────────────────────────────────────────────
function LineDrag(box, { line, handle, moved, stayed = () => {} }) {
  const EDGE = 90;  // px: a line dragged this near to the top or the bottom scrolls the page
  let held = null;  // { pointer, row, from, to, places, step, y, scroll, at, moving, timer }

  /** The line follows the pointer; another one makes room once the dragged one covers half of it. */
  function _follow() {
    const { row, from, places, step } = held, last = places.length - 1, mine = places[from];
    const dy = Math.max(places[0].top - mine.top, Math.min(places[last].bottom - mine.bottom, held.at - held.y + window.scrollY - held.scroll));
    const half = p => (p.top + p.bottom) / 2;
    let to = from;
    while (to < last && mine.bottom + dy > half(places[to + 1])) to++;
    while (to > 0 && mine.top + dy < half(places[to - 1])) to--;
    row.style.transform = `translateY(${dy}px)`;
    if (to === held.to) return;
    for (let i = Math.min(to, held.to); i <= Math.max(to, held.to); i++) {
      if (i !== from) places[i].row.style.transform = i > from && i <= to ? `translateY(${-step}px)` : i < from && i >= to ? `translateY(${step}px)` : '';
    }
    held.to = to;
  }

  function _scrollAlong() {
    const bar = document.getElementById('now-playing')?.getBoundingClientRect();
    const bottom = bar?.height ? Math.min(bar.top, innerHeight) : innerHeight;
    const by = !held.moving ? 0 : held.at < EDGE + 60 ? -1 : held.at > bottom - EDGE ? 1 : 0;
    if (by) {
      window.scrollBy(0, by * 9);
      _follow();
    }
    held.timer = requestAnimationFrame(_scrollAlong);
  }

  function _drop(keep) {
    const { row, from, to, places, timer } = held;
    cancelAnimationFrame(timer);
    held = null;
    document.body.classList.remove('line-dragging');
    row.classList.remove('dragged');
    places.forEach(p => { p.row.style.transform = ''; });
    if (keep && to !== from) moved(from, to);
    else stayed();
  }

  const _mine = e => held?.pointer === e.pointerId;  // not a second finger

  box.addEventListener('pointerdown', e => {
    const grip = e.target.closest(handle);
    if (!grip || e.button !== 0 || held) return;
    const rows = [...box.querySelectorAll(line)], row = grip.closest(line), from = rows.indexOf(row);
    const places = rows.map(r => { const { top, bottom } = r.getBoundingClientRect(); return { row: r, top, bottom }; });
    const gap = places.length > 1 ? places[1].top - places[0].bottom : 0;
    grip.setPointerCapture(e.pointerId);
    held = { pointer: e.pointerId, row, from, to: from, places, step: places[from].bottom - places[from].top + gap, y: e.clientY, at: e.clientY, scroll: window.scrollY, moving: false, timer: 0 };
    row.classList.add('dragged');
    document.body.classList.add('line-dragging');
    held.timer = requestAnimationFrame(_scrollAlong);
  });
  box.addEventListener('pointermove', e => {
    if (!_mine(e)) return;
    held.at = e.clientY;
    held.moving ||= Math.abs(held.at - held.y) > 4;  // a press alone moves nothing
    if (held.moving) _follow();
  });
  box.addEventListener('pointerup', e => { if (_mine(e)) _drop(true); });
  box.addEventListener('pointercancel', e => { if (_mine(e)) _drop(false); });
  document.addEventListener('keydown', e => {
    if (!held || e.key !== 'Escape') return;
    e.stopPropagation();  // it lets the line go, and closes nothing
    _drop(false);
  }, true);

  return { on: () => !!held, cancel: () => { if (held) _drop(false); } };
}
