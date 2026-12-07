// ─────────────────────────────────────────────────────────────────
//  WAVEFORM: SoundCloud style seek bar
//  The server measures each track's loudness once (server/waveform.py); the seek bar draws it as mirrored bars, the
//  played part in the accent color, the part up to the pointer lighter on hover. Click or drag to seek (player.js).
//  Without a waveform (other source, file that cannot be read) the plain seek line stays.
// ─────────────────────────────────────────────────────────────────

const Waveform = (() => {
  const BAR = 2;
  const GAP = 1;
  const SPLIT = 0.68;  // the bars above the base line; the reflection below takes the rest
  let wave = null;      // { trackId, points }
  let loadingId = null;
  let pos = 0;
  let dur = 0;
  let hover = null;     // 0..1 under the pointer, or null
  let _cache = null;    // bar heights for the current track and width

  const seekEl = () => document.getElementById('np-seek');
  const canvas = () => document.getElementById('np-wave');

  async function _load(trackId) {
    if (loadingId === trackId || wave?.trackId === trackId) return;
    loadingId = trackId;
    let data = null;
    try {
      const r = await fetch(`/api/tracks/${trackId}/waveform`);
      if (r.ok) data = await r.json();
    } catch (e) { /* plain seek line */ }
    if (loadingId !== trackId) return;  // the track changed meanwhile
    loadingId = null;
    wave = data && Array.isArray(data.points) && data.points.length ? { trackId, points: data.points } : null;
    _mode();
  }

  function _mode() {
    seekEl()?.classList.toggle('wave', !!wave);
    document.body.classList.toggle('np-has-wave', !!wave);  // the bar is taller: dialogs keep clear of it
    draw();
  }

  function update(s) {
    const t = s?.track;
    if (!t || s.external) {
      wave = null;
      loadingId = null;
      _mode();
      return;
    }
    if (wave?.trackId !== t.id) {
      if (wave) { wave = null; _mode(); }  // never show the previous track's shape
      _load(t.id);
    }
  }

  function setPosition(p, d) {
    pos = p || 0;
    dur = d || 0;
    if (wave) draw();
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
    const el = canvas();
    if (!el || !wave || el.offsetParent === null) return;
    const dpr = window.devicePixelRatio || 1;
    const w = el.clientWidth;
    const h = el.clientHeight;
    if (!w || !h) return;
    if (el.width !== Math.round(w * dpr) || el.height !== Math.round(h * dpr)) {
      el.width = Math.round(w * dpr);
      el.height = Math.round(h * dpr);
    }
    const ctx = el.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);
    const n = Math.max(1, Math.floor((w + GAP) / (BAR + GAP)));
    if (!_cache || _cache.wave !== wave || _cache.n !== n) _cache = { wave, n, bars: _bars(n) };  // redrawn every frame
    const bars = _cache.bars;
    const base = Math.round(h * SPLIT);
    // the played part ends at the exact pixel, inside a bar if need be: the bars are drawn twice, the played colors
    // clipped to the left of that pixel
    const edge = dur ? Math.min(1, pos / dur) * w : 0;
    const paint = (played) => {
      for (let i = 0; i < n; i++) {
        const x = i * (BAR + GAP);
        if (played ? x >= edge : x + BAR <= edge) continue;
        const at = (i + 0.5) / n;
        if (played) ctx.fillStyle = hover !== null && at > hover ? '#c9a77d' : '#fddcb1';
        else ctx.fillStyle = hover !== null && at <= hover ? 'rgba(253, 220, 177, 0.55)' : 'rgba(154, 143, 131, 0.55)';
        const up = Math.max(1, bars[i] * (base - 1));
        const down = Math.max(1, bars[i] * (h - base - 1));
        ctx.globalAlpha = 1;
        ctx.fillRect(x, base - up, BAR, up);
        ctx.globalAlpha = 0.45;  // reflection
        ctx.fillRect(x, base + 1, BAR, down);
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
  }

  function _ratio(e) {
    const r = seekEl().getBoundingClientRect();
    return Math.min(1, Math.max(0, (e.clientX - r.left) / r.width));
  }

  function init() {
    const el = seekEl();
    if (!el) return;
    el.addEventListener('pointermove', e => {
      if (!wave || e.pointerType === 'touch') return;
      hover = _ratio(e);
      draw();
    });
    el.addEventListener('pointerleave', () => { hover = null; if (wave) draw(); });
    if (window.ResizeObserver) new ResizeObserver(() => draw()).observe(el);
  }

  return { update, setPosition, draw, init };
})();
