// ─────────────────────────────────────────────────────────────────
//  VISUALIZER: spectrum bars in the now-playing bar
//  The music plays on the renderer, so there is no audio in the browser to analyse. The server computes each
//  track's spectrum once (server/spectrum.py) and the bars follow the playback position, estimated between polls.
// ─────────────────────────────────────────────────────────────────

const Visualizer = (() => {
  const BARS = 24;
  let spec = null;          // { trackId, fps, bands, frames, data }
  let loadingId = null;
  let anchor = { pos: 0, at: 0, playing: false, duration: 0 };
  let levels = new Float32Array(BARS);
  let peaks = new Float32Array(BARS);
  let raf = 0;
  let lastFrame = 0;

  const canvas = () => document.getElementById('np-viz');

  function _parse(buf, trackId) {
    const dv = new DataView(buf);
    if (buf.byteLength < 14 || String.fromCharCode(dv.getUint8(0), dv.getUint8(1), dv.getUint8(2), dv.getUint8(3)) !== 'WXS1') return null;
    const fps = dv.getFloat32(4, true);
    const bands = dv.getUint16(8, true);
    const frames = dv.getUint32(10, true);
    const data = new Uint8Array(buf, 14);
    if (data.length !== bands * frames) return null;
    // loudness reference: the 97th percentile of the track (sampled), so quiet and loud masters both fill the bars
    const hist = new Uint32Array(256);
    const step = Math.max(1, Math.floor(data.length / 20000));
    let n = 0;
    for (let i = 0; i < data.length; i += step) { hist[data[i]]++; n++; }
    let ref = 255;
    for (let v = 255, seen = 0; v > 0; v--) { seen += hist[v]; if (seen >= n * 0.03) { ref = v; break; } }
    return { trackId, fps, bands, frames, data, ref: Math.max(48, ref) };
  }

  async function _load(trackId) {
    if (loadingId === trackId || spec?.trackId === trackId) return;
    loadingId = trackId;
    try {
      const r = await fetch(`/api/tracks/${trackId}/spectrum`);
      const parsed = r.ok ? _parse(await r.arrayBuffer(), trackId) : null;
      if (loadingId === trackId) spec = parsed;
    } catch (e) {
      if (loadingId === trackId) spec = null;
    }
    if (loadingId === trackId) loadingId = null;
    _start();
  }

  /** Position now: the renderer reports whole seconds, so keep the local clock unless it drifts away. */
  function _position(now) {
    if (!anchor.playing) return anchor.pos;
    return Math.min(anchor.duration || Infinity, anchor.pos + (now - anchor.at) / 1000);
  }

  function update(s) {
    const t = s?.track;
    const el = canvas();
    if (!el) return;
    const show = !!(t && !s.external);
    el.classList.toggle('viz-off', !show);
    if (!show) {
      spec = null;
      anchor.playing = false;
      return;
    }
    const now = Date.now();
    const estimate = _position(now);
    const reported = s.position || 0;
    const sameTrack = spec?.trackId === t.id || loadingId === t.id;
    // RelTime is truncated to the second: the real position is in [reported, reported + 1)
    if (!sameTrack || !anchor.playing || estimate < reported - 0.25 || estimate > reported + 1.5) {
      anchor.pos = reported + (s.playing ? 0.5 : 0);
      anchor.at = now;
    } else {
      anchor.pos = estimate;
      anchor.at = now;
    }
    anchor.playing = !!s.playing;
    anchor.duration = t.duration || 0;
    if (spec?.trackId !== t.id) {
      spec = null;
      _load(t.id);
    }
    _start();
  }

  /** Spectrum bands at a position, grouped into BARS bars (0..1), interpolated between frames. */
  function _target(pos, out) {
    out.fill(0);
    if (!spec || !anchor.playing) return;
    const f = Math.max(0, Math.min(spec.frames - 1, pos * spec.fps));
    const i0 = Math.floor(f);
    const i1 = Math.min(spec.frames - 1, i0 + 1);
    const w = f - i0;
    const per = spec.bands / BARS;
    for (let b = 0; b < BARS; b++) {
      let sum = 0;
      const from = Math.floor(b * per);
      const to = Math.max(from + 1, Math.floor((b + 1) * per));
      for (let k = from; k < to; k++) {
        sum += spec.data[i0 * spec.bands + k] * (1 - w) + spec.data[i1 * spec.bands + k] * w;
      }
      const tilt = 1 + 0.5 * (b / (BARS - 1));  // highs carry less energy: lift them a little
      const v = Math.min(1, (sum / (to - from) / spec.ref) * tilt);
      out[b] = Math.pow(Math.max(0, (v - 0.15) / 0.85), 1.15);  // noise floor off
    }
  }

  const _target_buf = new Float32Array(BARS);

  function _draw(now) {
    raf = 0;
    const el = canvas();
    if (!el || el.offsetParent === null) return;  // hidden (phones, nothing playing): stop until the next update
    const dt = Math.min(0.1, lastFrame ? (now - lastFrame) / 1000 : 0.016);
    lastFrame = now;
    _target(_position(Date.now()), _target_buf);
    let active = false;
    for (let b = 0; b < BARS; b++) {
      const t = _target_buf[b];
      // quick attack, slower release, falling peak caps
      levels[b] = t > levels[b] ? levels[b] + (t - levels[b]) * Math.min(1, dt * 30) : Math.max(t, levels[b] - dt * 1.6);
      peaks[b] = levels[b] > peaks[b] ? levels[b] : Math.max(levels[b], peaks[b] - dt * 0.5);
      if (levels[b] > 0.002 || peaks[b] > 0.002 || t > 0) active = true;
    }
    _paint(el);
    if (active) raf = requestAnimationFrame(_draw);
  }

  function _paint(el) {
    const dpr = window.devicePixelRatio || 1;
    const w = el.clientWidth;
    const h = el.clientHeight;
    if (el.width !== Math.round(w * dpr) || el.height !== Math.round(h * dpr)) {
      el.width = Math.round(w * dpr);
      el.height = Math.round(h * dpr);
    }
    const ctx = el.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);
    const gap = 2;
    const bw = (w - gap * (BARS - 1)) / BARS;
    const grad = ctx.createLinearGradient(0, h, 0, 0);
    grad.addColorStop(0, '#e1c198');
    grad.addColorStop(1, '#fddcb1');
    for (let b = 0; b < BARS; b++) {
      const x = b * (bw + gap);
      const bh = Math.max(1, levels[b] * (h - 3));
      ctx.fillStyle = 'rgba(78, 69, 60, 0.35)';
      ctx.fillRect(x, h - 1, bw, 1);  // a faint floor, so the idle visualizer still reads as one
      ctx.fillStyle = grad;
      ctx.globalAlpha = 0.85;
      ctx.fillRect(x, h - bh, bw, bh);
      ctx.globalAlpha = 0.9;
      ctx.fillStyle = '#fddcb1';
      if (peaks[b] > 0.02) ctx.fillRect(x, h - 2 - peaks[b] * (h - 3), bw, 1.5);
      ctx.globalAlpha = 1;
    }
  }

  function _start() {
    if (!raf) {
      lastFrame = 0;
      raf = requestAnimationFrame(_draw);
    }
  }

  return { update, _parse };
})();
