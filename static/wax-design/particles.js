// wax-design: particles, for a small effect when something is done. Our own code, no library. Load it after theme.js.
//   WaxParticles.hearts(el)              a few hearts rise from an element (something was liked), in the theme's colours
//   WaxParticles.broken(el)              a heart cracks in two and falls (something is no longer liked)
//   WaxParticles.burst(n, make)          n particles at once: make(i, between) says what each one is (NEW, below);
//                                        x and y are pixels of the window
//   WaxParticles.running()               whether anything is drawn
// One canvas over the page and one frame loop, both there only while something moves. The canvas takes no taps. Nothing
// happens with prefers-reduced-motion or in a hidden page, and past MAX particles new ones are left out.
// The arithmetic (step, heart, piece) needs no page: tests/particles.test.js.
const WaxParticles = (() => {
  const MAX = 200;
  const DPR_MAX = 2;
  const FADE = 0.45;  // the last part of a life, spent fading
  // speeds in pixels a second, lives and delays in seconds
  const NEW = { x: 0, y: 0, vx: 0, vy: 0, weight: 0, drag: 0, sway: 0, swayAt: 0, delay: 0, life: 1, age: 0, size: 10, turn: 0, spin: 0, alpha: 1, shape: 'heart', color: '' };

  const between = (a, b) => a + Math.random() * (b - a);

  // ── arithmetic ──

  /** Moves a particle by `dt` seconds; false once its life is over. */
  function step(p, dt) {
    if (p.delay > 0) {
      p.delay -= dt;
      return true;
    }
    p.age += dt;
    if (p.age >= p.life) return false;
    p.vy += p.weight * dt;
    const slow = Math.exp(-p.drag * dt);
    p.vx *= slow;
    p.vy *= slow;
    p.x += (p.vx + Math.sin(p.swayAt + p.age * 2.2) * p.sway) * dt;
    p.y += p.vy * dt;
    p.turn += p.spin * dt;
    p.alpha = Math.min(1, (1 - p.age / p.life) / FADE);
    return true;
  }

  /** One heart of a like, from (x, y): up, a little to the side, gone after about a second. `r` is between(). */
  function heart(i, { x, y }, colors, r = between) {
    return {
      x: x + r(-5, 5), y: y - 4, vx: r(-46, 46), vy: r(-190, -95), weight: -20, drag: 1.1, sway: r(6, 20), swayAt: r(0, 6), delay: i * 0.018,
      life: r(0.8, 1.3), size: r(9, 18), turn: r(-0.35, 0.35), spin: r(-0.5, 0.5), shape: 'heart', color: colors[i % 4 === 3 ? 1 : 0],
    };
  }

  const PIECES = ['left', 'right', 'crumb', 'crumb', 'crumb', 'crumb', 'crumb'];

  /** One piece of a broken heart, from (x, y): the two halves hop, tip apart and fall, with a few crumbs of the crack. */
  function piece(i, { x, y }, colors, r = between) {
    const side = i % 2 ? 1 : -1;
    if (PIECES[i] !== 'crumb') {
      return { x, y: y - 6, vx: side * r(30, 38), vy: r(-140, -125), weight: 420, life: 0.95, size: 26, spin: side * r(0.7, 1), shape: PIECES[i], color: colors[0] };
    }
    return {
      x: x + r(-3, 3), y: y - 6 + r(-6, 6), vx: r(-55, 55), vy: r(-120, -40), weight: 420, delay: 0.08, life: r(0.5, 0.8), size: r(2.5, 4), shape: 'crumb', color: colors[1],
    };
  }

  // ── drawing ──
  const PIXEL_HEART = ['.##.##.', '#######', '#######', '.#####.', '..###..', '...#...'];  // a theme of big pixels (--wx-particle-shape)
  const PIXEL_CRACK = [3, 4, 3, 4, 3, 4];  // the first column of the right half, row by row
  const CRACK = [[-0.07, 0.24], [0.08, 0.08], [-0.08, -0.07], [0, -0.22]];  // from the tip up to the notch: the same for both halves, so they fit

  function _half(ctx, s, side) {
    ctx.scale(s, s);
    ctx.beginPath();
    ctx.moveTo(0, -0.22);
    ctx.bezierCurveTo(0, -0.3, side * 0.08, -0.46, side * 0.22, -0.5);
    ctx.bezierCurveTo(side * 0.5, -0.62, side * 0.9, -0.18, 0, 0.42);
    CRACK.forEach(([x, y]) => ctx.lineTo(x, y));
    ctx.fill();
  }

  function _pixels(ctx, s, has = () => true) {
    const u = Math.max(1, Math.round(s / 7));
    PIXEL_HEART.forEach((row, y) => [...row].forEach((c, x) => { if (c === '#' && has(x, y)) ctx.fillRect((x - 3.5) * u, (y - 3) * u, u, u); }));
  }

  const SHAPES = {
    heart(ctx, s) {
      ctx.scale(s, s);
      ctx.beginPath();
      ctx.moveTo(0, 0.42);
      ctx.bezierCurveTo(-0.9, -0.18, -0.5, -0.62, -0.22, -0.5);
      ctx.bezierCurveTo(-0.08, -0.46, 0, -0.3, 0, -0.22);
      ctx.bezierCurveTo(0, -0.3, 0.08, -0.46, 0.22, -0.5);
      ctx.bezierCurveTo(0.5, -0.62, 0.9, -0.18, 0, 0.42);
      ctx.fill();
    },
    left: (ctx, s) => _half(ctx, s, -1),
    right: (ctx, s) => _half(ctx, s, 1),
    crumb: (ctx, s) => ctx.fillRect(-s / 2, -s / 2, s, s),
    'pixel-heart': (ctx, s) => _pixels(ctx, s),
    'pixel-left': (ctx, s) => _pixels(ctx, s, (x, y) => x < PIXEL_CRACK[y]),
    'pixel-right': (ctx, s) => _pixels(ctx, s, (x, y) => x >= PIXEL_CRACK[y]),
    'pixel-crumb': (ctx, s) => ctx.fillRect(-2, -2, 4, 4),
  };

  let live = [];
  let canvas = null;
  let raf = 0;
  let last = 0;

  function _frame(ts) {
    raf = 0;
    const dt = last ? Math.min(0.05, (ts - last) / 1000) : 0;
    last = ts;
    live = live.filter(p => step(p, dt));
    if (!live.length) { _stop(); return; }
    const dpr = Math.min(DPR_MAX, window.devicePixelRatio || 1);
    const w = Math.round(window.innerWidth * dpr);
    const h = Math.round(window.innerHeight * dpr);
    if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h; }
    const ctx = canvas.getContext('2d');
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.clearRect(0, 0, w, h);
    for (const p of live) {
      if (p.delay > 0) continue;
      ctx.setTransform(dpr, 0, 0, dpr, p.x * dpr, p.y * dpr);
      if (!p.shape.startsWith('pixel')) ctx.rotate(p.turn);
      ctx.globalAlpha = p.alpha;
      ctx.fillStyle = p.color;
      SHAPES[p.shape](ctx, p.size);
    }
    raf = requestAnimationFrame(_frame);
  }

  /** Nothing left to show: no canvas, no clock. */
  function _stop() {
    cancelAnimationFrame(raf);
    raf = 0;
    last = 0;
    live = [];
    canvas?.remove();
    canvas = null;
  }

  function burst(n, make) {
    if (document.hidden || matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    for (let i = 0; i < n && live.length < MAX; i++) live.push({ ...NEW, ...make(i, between) });
    if (!live.length || raf) return;
    canvas = document.createElement('canvas');
    canvas.className = 'wx-particles';
    canvas.setAttribute('aria-hidden', 'true');
    canvas.style.cssText = 'position: fixed; inset: 0; width: 100%; height: 100%; pointer-events: none; z-index: 1090;';  // over the player bar, under the toasts
    document.body.appendChild(canvas);
    raf = requestAnimationFrame(_frame);
  }

  /** `n` particles of `make` from the middle of an element, in the theme's colours and shapes. */
  function _from(el, n, make, roles) {
    const box = el.getBoundingClientRect();
    if (!box.width) return;  // not on screen
    const at = { x: box.left + box.width / 2, y: box.top + box.height / 2 };
    const colors = roles.map(role => WaxDesign.color(WaxDesign.token(el, role)));
    const pixel = WaxDesign.token(el, 'particle-shape') === 'pixel' ? 'pixel-' : '';
    burst(n, i => { const p = make(i, at, colors); return { ...p, shape: pixel + p.shape }; });
  }

  const hearts = el => _from(el, 8, heart, ['danger', 'primary']);
  const broken = el => _from(el, PIECES.length, piece, ['outline', 'outline']);

  if (typeof document !== 'undefined') document.addEventListener('visibilitychange', () => { if (document.hidden) _stop(); });

  return { hearts, broken, burst, step, heart, piece, running: () => !!raf, NEW };
})();

if (typeof module !== 'undefined') module.exports = WaxParticles;
