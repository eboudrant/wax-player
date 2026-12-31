// ─────────────────────────────────────────────────────────────────
//  WAVEFORM: SoundCloud style seek bar
//  The server measures each track's loudness once (server/waveform.py); the seek bar draws it as mirrored bars, the
//  played part in the accent color, the part up to the pointer lighter on hover. Click or drag to seek (player.js).
//  Without a waveform (other source, file that cannot be read) the plain seek line stays.
// ─────────────────────────────────────────────────────────────────

const Waveform = (() => {
  const BAR = 2;
  const GAP = 1;
  // a theme can ask for blocks (--wx-wave-block: their width in pixels, heights in whole blocks) and a pointer where the
  // played part ends (--wx-wave-pointer: its colour)
  const SPLIT = 0.68;  // the bars above the base line; the reflection below takes the rest
  let wave = null;      // { trackId, points }: one shape, drawn in every seek bar
  let loadingId = null;
  let room = false;     // an episode plays: its waveform can come while it does, so its place is kept free
  let waits = false;    // a waveform is there, and a finger on the seek bar
  let none = null;  // the track that has no waveform: the state comes each second, and the server would look at the file each time

  // the colours of the played part, the hovered part ahead, the hovered part behind, the rest: the canvas's own
  // wax-design tokens (--wx-wave-*, styles.css), so each seek bar takes the colours of the theme it is in
  function _colors(c) {
    const s = getComputedStyle(c);
    const v = name => s.getPropertyValue(`--wx-wave-${name}`).trim();
    return {
      played: WaxDesign.color(v('played')),
      playedAhead: WaxDesign.color(v('ahead')),
      hovered: WaxDesign.color(v('hover'), v('hover-alpha')),
      rest: WaxDesign.color(v('rest'), v('rest-alpha')),
      block: Math.max(0, Math.round(Number(v('block')) || 0)),
      pointer: v('pointer') === 'none' ? '' : WaxDesign.color(v('pointer')),
    };
  }

  // the seek bars with a waveform: the player bar, and the Now Playing screen
  // px: the played part's edge as last drawn (playedEdge in helpers.js; -1: nothing drawn)
  const TARGETS = {
    bar: { seek: 'np-seek', canvas: 'np-wave', pos: 0, dur: 0, hover: null, cache: null, px: -1 },
    full: { seek: 'npf-seek', canvas: 'npf-wave', pos: 0, dur: 0, hover: null, cache: null, px: -1 },
  };
  const el = id => document.getElementById(id);

  async function _load(trackId) {
    if (loadingId === trackId || wave?.trackId === trackId || none === trackId) return;
    loadingId = trackId;
    let data = null, there = false;
    try {
      const r = await fetch(`/api/tracks/${trackId}/waveform`);
      if (r.ok) data = await r.json();
      there = ![502, 503, 504].includes(r.status);  // the server's own word
    } catch (e) { /* plain seek line */ }
    if (loadingId !== trackId) return;  // the track changed meanwhile
    loadingId = null;
    wave = data && Array.isArray(data.points) && data.points.length ? { trackId, points: data.points } : null;
    if (!wave && there) none = trackId;
    _mode();
  }

  function _mode() {
    const seeks = Object.values(TARGETS).map(t => el(t.seek)).filter(Boolean);
    waits = !!wave && seeks.some(e => e.classList.contains('dragging'));  // not under a finger: when it lets go
    if (waits) return;
    const tall = !!wave || room;
    for (const e of seeks) {
      e.classList.toggle('tall', tall);
      e.classList.toggle('wave', !!wave);
    }
    document.body.classList.toggle('np-tall-seek', tall);  // the bar is taller: dialogs keep clear of it
    draw();
  }

  function update(s) {
    const t = s?.track;
    const had = room;
    room = !!t && !s.external && isEpisode(t);
    if (!t || s.external || (isEpisode(t) && !t.waveform)) {  // an episode has one a while after it was played first
      wave = null;
      loadingId = null;
      _mode();
      return;
    }
    if (waits) _mode();
    if (wave?.trackId !== t.id) {
      if (wave || room !== had) { wave = null; _mode(); }  // never show the previous track's shape
      _load(t.id);
    }
  }

  /** Where the track is, for one seek bar ('bar': the player bar, 'full': the Now Playing screen, which previews drags). */
  function setPosition(p, d, which = 'bar') {
    const t = TARGETS[which];
    t.pos = p || 0;
    t.dur = d || 0;
    if (!wave) return;
    // called on every frame: drawn again only when the played part's edge moves, by a part of a pixel
    const c = el(t.canvas);
    if (c && playedEdge(t.pos, t.dur, c.clientWidth) === t.px && c.width === Math.round(c.clientWidth * (window.devicePixelRatio || 1))) return;
    _draw(t);
  }

  /** Bar heights (0..1) for n bars: the loudest point of each bar's share of the track. */
  function _bars(n) {
    const pts = wave.points;
    const out = new Float32Array(n);
    for (let i = 0; i < n; i++) {
      const from = Math.floor((i * pts.length) / n);
      const to = Math.max(from + 1, Math.floor(((i + 1) * pts.length) / n));
      let m = 0;
      for (let k = from; k < to; k++) if (pts[k] > m) m = pts[k];
      out[i] = Math.max(0.04, Math.pow(m / 255, 1.6));  // curve: louder and quieter passages stand apart
    }
    return out;
  }

  function draw() {
    for (const t of Object.values(TARGETS)) _draw(t);
  }

  function _draw(t) {
    const c = el(t.canvas);
    if (!c || !wave || c.offsetParent === null) return;
    const dpr = window.devicePixelRatio || 1;
    const w = c.clientWidth;
    const h = c.clientHeight;
    if (!w || !h) return;
    if (c.width !== Math.round(w * dpr) || c.height !== Math.round(h * dpr)) {
      c.width = Math.round(w * dpr);
      c.height = Math.round(h * dpr);
    }
    const ctx = c.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);
    const colors = _colors(c);
    const bw = colors.block || BAR;
    const gap = colors.block ? Math.max(1, Math.round(colors.block / 2)) : GAP;
    const step = h2 => (colors.block ? Math.max(colors.block, Math.ceil(h2 / colors.block) * colors.block) : h2);
    const n = Math.max(1, Math.floor((w + gap) / (bw + gap)));
    if (!t.cache || t.cache.wave !== wave || t.cache.n !== n) t.cache = { wave, n, bars: _bars(n) };  // redrawn every frame
    const bars = t.cache.bars;
    const base = Math.round(h * SPLIT);
    const hover = t.hover;
    // the played part ends at the exact place, inside a bar if need be: the bars are drawn twice, the played colors
    // clipped to the left of that pixel
    const edge = t.dur ? Math.min(1, t.pos / t.dur) * w : 0;
    t.px = playedEdge(t.pos, t.dur, w);
    const paint = (played) => {
      for (let i = 0; i < n; i++) {
        const x = i * (bw + gap);
        if (played ? x >= edge : x + bw <= edge) continue;
        const at = (i + 0.5) / n;
        if (played) ctx.fillStyle = hover !== null && at > hover ? colors.playedAhead : colors.played;
        else ctx.fillStyle = hover !== null && at <= hover ? colors.hovered : colors.rest;
        const up = Math.min(base - 1, step(Math.max(1, bars[i] * (base - 1))));
        const down = Math.min(h - base - 1, step(Math.max(1, bars[i] * (h - base - 1))));
        ctx.globalAlpha = 1;
        ctx.fillRect(x, base - up, bw, up);
        ctx.globalAlpha = 0.45;  // reflection
        ctx.fillRect(x, base + (colors.block ? Math.min(2, h - base - 1) : 1), bw, down);
      }
    };
    paint(false);
    if (edge > 0) {
      ctx.save();
      ctx.beginPath();
      ctx.rect(0, 0, edge, h);
      ctx.clip();
      ctx.clearRect(0, 0, edge, h);
      paint(true);
      ctx.restore();
    }
    ctx.globalAlpha = 1;
    if (colors.pointer && t.dur) {  // the pointer of a tuning dial, where the played part ends
      ctx.fillStyle = colors.pointer;
      ctx.fillRect(Math.round(Math.min(w - 2, Math.max(0, edge - 1))), 0, 2, h);
    }
  }

  /** A piece of the waveform, larger, in a canvas of its own: `at` says which second is at which pixel. False: there is no waveform. */
  function piece(c, dur, at) {
    const dpr = window.devicePixelRatio || 1, w = c.clientWidth, h = c.clientHeight;
    if (!wave || !dur || !w || !h) return false;
    c.width = Math.round(w * dpr);
    c.height = Math.round(h * dpr);
    const ctx = c.getContext('2d'), pts = wave.points, base = Math.round(h * SPLIT);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.fillStyle = _colors(c).rest;
    for (let x = 0; x < w; x += BAR + GAP) {
      const p = Math.min(pts.length - 1, Math.max(0, at(x + BAR / 2) / dur * pts.length - 0.5)), i = Math.floor(p);
      const loud = Math.max(0.04, Math.pow((pts[i] + (p - i) * ((pts[i + 1] ?? pts[i]) - pts[i])) / 255, 1.6));  // between two points: from one to the other
      ctx.globalAlpha = 1;
      ctx.fillRect(x, base - Math.max(1, loud * (base - 1)), BAR, Math.max(1, loud * (base - 1)));
      ctx.globalAlpha = 0.45;
      ctx.fillRect(x, base + 1, BAR, Math.max(1, loud * (h - base - 1)));
    }
    return true;
  }

  function init() {
    for (const t of Object.values(TARGETS)) {
      const seek = el(t.seek);
      if (!seek) continue;
      const ratio = e => {
        const r = seek.getBoundingClientRect();
        return Math.min(1, Math.max(0, (e.clientX - r.left) / r.width));
      };
      seek.addEventListener('pointermove', e => {
        if (!wave || e.pointerType === 'touch') return;
        t.hover = ratio(e);
        _draw(t);
      });
      seek.addEventListener('pointerleave', () => { t.hover = null; if (wave) _draw(t); });
      if (window.ResizeObserver) new ResizeObserver(() => _draw(t)).observe(seek);
    }
  }

  document.addEventListener('wx-themechange', () => draw());  // the theme changed: its colours

  return { update, setPosition, draw, piece, init };
})();
