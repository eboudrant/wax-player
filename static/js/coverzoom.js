// ─────────────────────────────────────────────────────────────────
//  COVER ZOOM: two fingers on a cover (an album's page, Now Playing) lift it over the darkened page: apart it grows, together
//  it moves along. It goes back into its place as soon as one lifts. Only when both begin on the cover: elsewhere two fingers
//  do what the browser does. A pinch on a trackpad does the same; with a mouse there is nothing new.
// ─────────────────────────────────────────────────────────────────
const CoverZoom = (() => {
  const BACK_MS = 320;
  const EASE = 'cubic-bezier(0.22, 0.8, 0.3, 1)';
  const LARGEST = 5;
  const DARK = 0.72;  // of the page behind, once the cover is well over its place
  const WHEEL_REST = 180;  // ms without a wheel event: a trackpad's pinch is over (Chrome and Firefox tell no end)
  const NO_TAP = 400;  // ms after a pinch in which a click is part of it

  /** Where the cover is drawn. `rect`: its place; `from`: the point between the fingers as they came down; `at`: where that is now; `scale`: how
   *  far they are apart, against then. That point stays under the fingers, and the cover is never smaller than its place. */
  function placed(rect, from, at, scale) {
    const s = Math.min(LARGEST, Math.max(1, scale));
    return { s, x: at.x - rect.left - s * (from.x - rect.left), y: at.y - rect.top - s * (from.y - rect.top) };
  }

  const between = (a, b) => ({ x: (a.clientX + b.clientX) / 2, y: (a.clientY + b.clientY) / 2 });
  const apart = (a, b) => Math.max(1, Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY));

  let up = null;  // the cover that is lifted: { box, layer, dark, copy, rect, from }
  let fingers = 0;  // on the screen
  let ctrl = false;  // the key itself is held: a wheel then is a mouse's, not a pinch
  if (typeof document !== 'undefined') {
    for (const type of ['keydown', 'keyup']) document.addEventListener(type, e => { ctrl = type === 'keydown' ? ctrl || e.key === 'Control' : ctrl && e.key !== 'Control'; }, true);
    for (const type of ['touchstart', 'touchend', 'touchcancel']) document.addEventListener(type, e => { fingers = e.touches.length; }, { capture: true, passive: true });
    window.addEventListener('blur', () => { ctrl = false; drop(); });
    window.addEventListener('resize', () => drop());
  }

  /** Back in its place at once, or `after` it went there. */
  function drop() {
    if (!up) return;
    const { box, layer } = up;
    up = null;
    layer.remove();
    box.classList.remove('cover-lifted');
  }

  /** The corners of the cover's place: its own, or those of what cuts it. */
  const _corners = box => [box, box.parentElement].map(el => getComputedStyle(el).borderRadius).find(r => parseFloat(r)) || '0';

  function lift(box, from) {
    drop();
    const img = box.querySelector('img');
    const rect = box.getBoundingClientRect();
    if (!img?.complete || !img.naturalWidth || !rect.width) return false;
    const layer = document.createElement('div');
    layer.className = 'cover-zoom';
    layer.setAttribute('aria-hidden', 'true');
    const dark = document.createElement('div');
    dark.className = 'cover-zoom-dark';
    const copy = document.createElement('div');
    copy.className = 'cover-zoom-cover';
    Object.assign(copy.style, { left: `${rect.left}px`, top: `${rect.top}px`, width: `${rect.width}px`, height: `${rect.height}px`, borderRadius: _corners(box) });
    const picture = img.cloneNode();
    picture.removeAttribute('onerror');
    copy.append(picture);
    layer.append(dark, copy);
    document.body.append(layer);
    box.classList.add('cover-lifted');
    up = { box, layer, dark, copy, rect, from };
    return true;
  }

  function move(at, scale) {
    const { s, x, y } = placed(up.rect, up.from, at, scale);
    up.copy.style.transform = `translate(${x}px, ${y}px) scale(${s})`;
    up.dark.style.opacity = DARK * Math.min(1, (s - 1) / 0.5 + Math.hypot(at.x - up.from.x, at.y - up.from.y) / 200);
  }

  function letGo() {
    const was = up;
    if (!was || was.goes) return;
    if (!motionOk()) return drop();
    was.goes = true;
    const how = { duration: BACK_MS, easing: EASE, fill: 'forwards' };
    was.dark.animate({ opacity: 0 }, how);
    was.copy.animate({ transform: 'translate(0, 0) scale(1)' }, how).onfinish = () => { if (up === was) drop(); };
  }

  /** `box`: what holds the cover's picture. `shows`: whether the picture shows now. */
  function on(box, shows = () => true) {
    // the page itself is enlarged: two fingers are for that, or it could not be made small again where the cover fills the screen
    const can = () => shows() && (window.visualViewport?.scale || 1) < 1.01;
    let pair = null;  // the two fingers: { a, b, apart }, by their numbers
    let spent = false;  // the pinch is over, and a finger is still down: it does nothing more
    let heard = null;
    let pinched = -Infinity;
    let rest = null, wheel = 1;
    const active = () => up?.box === box && !up.goes;
    const over = () => { pinched = performance.now(); letGo(); };

    // the moves and the end are heard on what the fingers touched: a picture that is changed meanwhile leaves the box, and is told of them all the same
    const finger = (e, id) => [...e.touches].find(t => t.identifier === id);
    function moved(e) {
      if (e.cancelable) e.preventDefault();
      const a = pair && finger(e, pair.a), b = pair && finger(e, pair.b);
      if (a && b && active()) move(between(a, b), apart(a, b) / pair.apart);
    }
    function lifted(e) {
      fingers = e.touches.length;
      if (pair && !(finger(e, pair.a) && finger(e, pair.b))) {
        pair = null;
        spent = true;
        over();
      }
      if (!e.touches.length) begin();
    }
    /** No finger is down any more, or a first one is: nothing is left of the last pinch. */
    function begin() {
      heard?.abort();
      heard = pair = null;
      spent = false;
    }
    box.addEventListener('touchstart', e => {
      if (e.touches.length === 1) begin();
      if (pair || spent) return e.preventDefault();  // a third one, or one more after the pinch
      if (e.touches.length !== 2 || !can() || !e.cancelable || ![...e.touches].every(t => box.contains(t.target))) return;
      const [a, b] = e.touches;
      if (!lift(box, between(a, b))) return;
      clearTimeout(rest);
      pinch?.abort();
      pair = { a: a.identifier, b: b.identifier, apart: apart(a, b) };
      heard = new AbortController();
      for (const el of new Set([a.target, b.target])) {
        el.addEventListener('touchmove', moved, { passive: false, signal: heard.signal });
        for (const type of ['touchend', 'touchcancel']) el.addEventListener(type, lifted, { signal: heard.signal });
      }
      e.preventDefault();
    }, { passive: false });

    // a trackpad in Safari. The rest of it is heard on what it began on and on the window: the cover may be drawn again meanwhile, or its page left
    let pinch = null;
    box.addEventListener('gesturestart', e => {
      if (pair || spent) return e.preventDefault();  // the page stays as large as it is
      if (fingers || !can() || !lift(box, { x: e.clientX, y: e.clientY })) return;
      e.preventDefault();
      clearTimeout(rest);
      pinch?.abort();
      const mine = pinch = new AbortController();
      const change = g => {
        g.preventDefault();
        if (active()) move({ x: g.clientX, y: g.clientY }, g.scale);
      };
      const end = () => {
        if (mine.signal.aborted) return;
        mine.abort();
        if (active()) over();
      };
      for (const el of [e.target, window]) {
        el.addEventListener('gesturechange', change, { capture: true, signal: mine.signal });
        el.addEventListener('gestureend', end, { capture: true, signal: mine.signal });
      }
    });
    box.addEventListener('gesturechange', e => { if (pair || spent) e.preventDefault(); });

    // and in the other browsers: a wheel with Ctrl, which nobody holds
    box.addEventListener('wheel', e => {
      if (!e.ctrlKey || ctrl || !can()) return;
      const at = { x: e.clientX, y: e.clientY };
      if (!active()) {
        if (!lift(box, at)) return;
        wheel = 1;
      }
      e.preventDefault();
      wheel = Math.min(LARGEST, Math.max(1, wheel * Math.exp(-e.deltaY * 0.01)));
      move(at, wheel);
      clearTimeout(rest);
      rest = setTimeout(over, WHEEL_REST);
    }, { passive: false });

    box.addEventListener('click', e => {
      if (!active() && performance.now() - pinched > NO_TAP) return;
      e.preventDefault();
      e.stopPropagation();
    }, true);
  }

  return { on, placed };
})();

if (typeof module !== 'undefined') module.exports = { CoverZoom };
