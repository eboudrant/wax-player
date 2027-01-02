// ─────────────────────────────────────────────────────────────────
//  HOLD AND DRAG: a name in a row (a tab, a tag) is held for a moment, lifts, and is dragged to another place; the others make room, and the row scrolls
//  along at its ends. A short click does what it always does, and a finger that moves before the name has lifted scrolls the row.
//  Held and let go in its place, by a right click or by the menu key: `menu`. What a new order means is the row's own (order.js).
//
//    HoldDrag(box, { item: '[data-tag]', may: () => true, moved: (el, to) => …, menu: el => …, done: () => … });   to: its new place among the items that are seen
//    done: let go, in whatever way. Meanwhile the row has the class `holding` and is not to be drawn again
// ─────────────────────────────────────────────────────────────────
function HoldDrag(box, { item, may, moved, menu, done = () => {} }) {
  const HOLD = 400;  // ms
  const STILL = 8;   // px a finger may move meanwhile
  const EDGE = 48;   // px: this near to an end of the row it scrolls
  let waits = null;  // { el, pointer, x, y, timer }
  let held = null;   // { el, pointer, from, to, places, step, x, at, scroll, moving, timer }
  let swallow = 0;   // until then a click is the end of this one, and no click
  let asked = 0;     // when the keyboard opened the menu: some browsers send a right click for the same key

  const _forget = () => { clearTimeout(waits?.timer); waits = null; };
  const _items = () => [...box.querySelectorAll(item)].filter(el => el.getClientRects().length);

  function _lift() {
    const { el, pointer, x } = waits, all = _items(), from = all.indexOf(el);
    waits = null;
    if (from < 0) return;
    const places = all.map(e => { const r = e.getBoundingClientRect(); return { el: e, left: r.left, right: r.right }; });
    const gap = places.length > 1 ? places[1].left - places[0].right : 0, mine = places[from];
    held = { el, pointer, from, to: from, places, step: mine.right - mine.left + gap, x, at: x, scroll: box.scrollLeft, moving: false, timer: requestAnimationFrame(_scrollAlong) };
    try { el.setPointerCapture(pointer); } catch (e) { /* it is up already */ }
    box.classList.add('holding');
    el.classList.add('held');
    navigator.vibrate?.(10);
  }

  function _follow() {
    const { el, from, places, step } = held, last = places.length - 1, mine = places[from];
    const dx = Math.max(places[0].left - mine.left, Math.min(places[last].right - mine.right, held.at - held.x + box.scrollLeft - held.scroll));
    const half = p => (p.left + p.right) / 2;
    let to = from;
    while (to < last && mine.right + dx > half(places[to + 1])) to++;
    while (to > 0 && mine.left + dx < half(places[to - 1])) to--;
    el.style.translate = `${dx}px`;
    held.to = to;
    places.forEach((p, i) => { if (i !== from) p.el.style.translate = i > from && i <= to ? `${-step}px` : i < from && i >= to ? `${step}px` : ''; });
  }

  function _scrollAlong() {
    const r = box.getBoundingClientRect(), by = !held.moving ? 0 : held.at < r.left + EDGE ? -1 : held.at > r.right - EDGE ? 1 : 0, was = box.scrollLeft;
    if (by) {
      box.scrollLeft += by * 7;
      if (box.scrollLeft !== was) _follow();
    }
    held.timer = requestAnimationFrame(_scrollAlong);
  }

  function _drop(keep) {
    const { el, from, to, places, moving, timer } = held;
    cancelAnimationFrame(timer);
    held = null;
    swallow = keep ? Date.now() + 80 : Infinity;  // put back by Esc: the button is still down
    box.classList.remove('holding');
    el.classList.remove('held');
    places.forEach(p => { p.el.style.translate = ''; });
    if (keep && moving && to !== from) moved(el, to);
    done();
    if (keep && !moving) menu(el);
  }

  box.addEventListener('pointerdown', e => {
    const el = e.target.closest(item);
    swallow = 0;  // another press: its click counts
    if (held || waits) return _forget();  // a second finger
    if (!el || e.button !== 0 || e.ctrlKey || !may()) return;
    waits = { el, pointer: e.pointerId, x: e.clientX, y: e.clientY, timer: setTimeout(_lift, HOLD) };
  });
  document.addEventListener('pointermove', e => {
    if (waits?.pointer === e.pointerId && Math.hypot(e.clientX - waits.x, e.clientY - waits.y) > STILL) _forget();
    if (held?.pointer !== e.pointerId) return;
    held.at = e.clientX;
    held.moving ||= Math.abs(held.at - held.x) > 4;
    if (held.moving) _follow();
  });
  document.addEventListener('pointerup', e => {
    if (waits?.pointer === e.pointerId) _forget();
    if (held?.pointer === e.pointerId) _drop(true);
    else if (swallow === Infinity) swallow = Date.now() + 80;
  });
  document.addEventListener('pointercancel', e => {
    if (waits?.pointer === e.pointerId) _forget();
    if (held?.pointer !== e.pointerId) return;
    _drop(false);
    swallow = 0;  // no click follows
  });
  box.addEventListener('touchmove', e => { if (held) e.preventDefault(); }, { passive: false });  // it is dragged: the row does not scroll too
  box.addEventListener('dragstart', e => { if (held) e.preventDefault(); });  // a link that a mouse drags
  box.addEventListener('click', e => {
    if (Date.now() > swallow) return;
    e.preventDefault();
    e.stopImmediatePropagation();
  }, true);
  box.addEventListener('contextmenu', e => {
    const el = e.target.closest(item);
    if (!el || !may()) return;
    e.preventDefault();
    if (waits || held || Date.now() - asked < 700) return;  // a long press on Android, or the key that has opened it already
    menu(el);
  });
  box.addEventListener('keydown', e => {
    const el = e.target.closest(item);
    if (!el || !may() || (e.key !== 'ContextMenu' && !(e.key === 'F10' && e.shiftKey))) return;
    e.preventDefault();
    asked = Date.now();
    menu(el);
  });
  document.addEventListener('keydown', e => {
    if (!held || e.key !== 'Escape') return;
    e.stopImmediatePropagation();  // back where it was, and nothing else closes
    _drop(false);
  }, true);

  return { on: () => !!held };
}
