// ─────────────────────────────────────────────────────────────────
//  METER FACES: the newer looks of the VU meters, chosen by the app's theme (--wx-meter-face in styles.css). The warm and
//  blue faces are drawn in nowplaying.js; these five here, on the same scale and with the same needle, so the timing and
//  the sensitivity of a device apply to all of them:
//    amber   a window lit orange-yellow in a black panel: dB over the arc, watts under it, three light lines (Black hifi)
//    silver  the same window in satin aluminium, engraved in black (Silver hifi)
//    light   a silver card: a double line, figures turned with it, percent under it, a thick red end, a metal hub (Graphite)
//    dark    the same at night: pale lines on black (Graphite, the meters it starts with)
//    pixel   a needle meter in big pixels, drawn small and shown enlarged without smoothing (Pixel)
//  Every face fills its whole canvas: the frames of all the faces are the same size.
//  MeterFaces.draw(face, ctx, w, h, m) draws one, where m = { ch: 0|1, x: the needle's travel 0..1, lamp: 0..1 (a peak),
//  light: 0..1 (the lamps behind the face: on while playing), travel: dB -> 0..1, power: the rated power in watts }.
//  Also used by the showcase (static/lab/components.html).
//  A theme with two faces names them in --wx-meter-choice ("dark light": the first is the one it starts with): the look chosen
//  (Settings > Appearance, server/appearance.py) is MeterFaces.look(), put on <html> as data-meters, where styles.css reads it.
//  This browser remembers it, so the meters show it before the server's status comes.
// ─────────────────────────────────────────────────────────────────

const MeterFaces = (() => {
  // wax-design: meter face materials: begin. The colours of the drawn objects, not of a theme.
  const M = {
    amber: {
      panel: '17 16 14', rim: '74 68 56', deep: '60 36 6', glow: ['236 158 26', '247 180 44', '255 208 88', '240 168 40'],
      hot: '255 232 140', burn: '150 76 0', ink: '38 24 6', red: '186 34 12', needle: '24 16 8', shadow: '90 44 0', lines: '255 246 206', shade: '60 24 0',
    },
    silver: {
      panel: '233 231 225', rim: '120 112 98', deep: '112 108 100', glow: ['196 193 186', '226 224 219', '246 245 241', '214 211 204'],
      hot: '255 255 253', burn: '96 90 80', ink: '30 27 23', red: '186 34 12', needle: '20 18 16', shadow: '60 54 46', lines: '150 144 134', shade: '70 64 56',
    },
    light: { card: [222, 206, 188, 226, 246], ink: '22 23 25', red: '214 46 34', needle: '28 29 31', shadow: '0 0 0', bright: '255 255 255', hub: [30, 210, 26, 60, 220], eye: '236 236 236' },
    dark: { card: '4 5 8', rim: '52 54 58', ink: '196 214 240', red: '240 70 52', needle: '214 228 250', hub: [70, 235, 60, 100, 250] },
    pixel: { panel: '36 36 36', ink: '255 255 255', red: '255 92 92', off: '80 80 80', key: '255 255 255', keyInk: '0 0 0', keyEdge: '150 150 150' },
  };
  // wax-design: meter face materials: end

  const NAMES = Object.keys(M);
  const col = (c, a = 1) => WaxDesign.color(c, a);
  const grey = (v, a = 1) => WaxDesign.color(`${v} ${v} ${v}`, a);

  // the dial's marks: [dB, label]; the figures are the dB below 0, as on every face of the app
  const FINE = [[-40, '40'], [-35], [-30, '30'], [-25], [-20, '20'], [-15], [-10, '10'], [-7], [-5, '5'], [-3], [-2], [-1], [0, '0'], [1], [2], [3, '3']];

  /** Drawing on an arc around (px, py): angle of a travel, a point, an arc, a mark, a figure turned with the dial. */
  function _dial(ctx, { px, py, swing }) {
    const ang = t => ((-swing + 2 * swing * t) * Math.PI) / 180;
    const at = (t, r) => [px + Math.sin(ang(t)) * r, py - Math.cos(ang(t)) * r];
    const arc = (a, b, r, color, width) => {
      ctx.beginPath(); ctx.strokeStyle = color; ctx.lineWidth = width;
      ctx.arc(px, py, r, ang(a) - Math.PI / 2, ang(b) - Math.PI / 2); ctx.stroke();
    };
    const line = (t, r1, r2, color, width) => {
      const [a, b] = at(t, r1);
      const [c, d] = at(t, r2);
      ctx.beginPath(); ctx.strokeStyle = color; ctx.lineWidth = width; ctx.moveTo(a, b); ctx.lineTo(c, d); ctx.stroke();
    };
    const text = (t, r, s, color, font, turn = 1) => {
      const [a, b] = at(t, r);
      ctx.save(); ctx.translate(a, b); ctx.rotate(ang(t) * turn);
      ctx.fillStyle = color; ctx.font = font; ctx.textAlign = 'center'; ctx.textBaseline = 'middle'; ctx.fillText(s, 0, 0);
      ctx.restore();
    };
    return { at, arc, line, text };
  }

  const _round = (ctx, w, h, r) => { ctx.beginPath(); ctx.roundRect(0, 0, w, h, r); };

  function _window(ctx, w, h, m, F) {
    const lit = 0.25 + 0.75 * m.light, font = '"Barlow Semi Condensed", Barlow, sans-serif';
    const r = Math.min(10, h * 0.06);
    ctx.save(); _round(ctx, w, h, r); ctx.clip();
    ctx.fillStyle = col(F.deep); ctx.fillRect(0, 0, w, h);
    const g = ctx.createLinearGradient(0, 0, 0, h);
    [0, 0.45, 0.8, 1].forEach((q, i) => g.addColorStop(q, col(F.glow[i], lit)));
    ctx.fillStyle = g; ctx.fillRect(0, 0, w, h);
    const v = ctx.createRadialGradient(w / 2, h * 0.62, h * 0.25, w / 2, h * 0.58, w * 0.62);
    v.addColorStop(0, col(F.hot, 0.45 * lit)); v.addColorStop(1, col(F.burn, 0.3));
    ctx.fillStyle = v; ctx.fillRect(0, 0, w, h);
    const ink = col(F.ink, 0.4 + 0.6 * lit), red = col(F.red, 0.4 + 0.6 * lit);
    const px = w / 2, py = h * 1.1, R = h * 0.82, D = _dial(ctx, { px, py, swing: 42 }), t0 = m.travel(0), thin = Math.max(1.2, h * 0.012);
    D.arc(0, t0, R, ink, thin); D.arc(t0, 1, R, red, h * 0.022);
    for (const [db, l] of FINE) {
      const t = m.travel(db), c = db >= 0 ? red : ink;
      D.line(t, R, R + h * (l ? 0.066 : 0.04), c, l ? thin * 1.1 : Math.max(1, thin * 0.7));
      if (l) D.text(t, R + h * 0.118, l, c, `700 ${Math.max(9, h * 0.088)}px ${font}`);
    }
    for (const db of [-40, -30, -20, -10, 0]) {  // watts: the rated power at 0 dB
      const t = m.travel(db), p = m.power * Math.pow(10, db / 10), c = db >= 0 ? red : ink;
      D.line(t, R, R - h * 0.022, c, thin * 0.7);
      D.text(t, R - h * 0.056, p >= 10 ? String(Math.round(p)) : String(Number(p.toPrecision(2))), c, `600 ${Math.max(7, h * 0.046)}px ${font}`);
    }
    D.text(-0.075, R + h * 0.015, '\u2212', ink, `600 ${h * 0.11}px ${font}`, 0.5);
    D.text(1.07, R + h * 0.015, '+', red, `${m.lamp > 0.02 ? 800 : 600} ${h * 0.11}px ${font}`, 0.5);  // the peak: the plus lights
    ctx.textAlign = 'center'; ctx.textBaseline = 'middle'; ctx.fillStyle = ink;
    ctx.font = `600 ${Math.max(8, h * 0.072)}px ${font}`; ctx.letterSpacing = `${h * 0.004}px`; ctx.fillText('DECIBELS', px, h * 0.58);
    ctx.font = `500 ${Math.max(7, h * 0.05)}px ${font}`; ctx.fillText('watts', px, h * 0.65); ctx.letterSpacing = '0px';
    const t = Math.max(-0.02, m.x);
    ctx.save(); ctx.translate(h * 0.014, h * 0.012); D.line(t, 0, R + h * 0.07, col(F.shadow, 0.3), h * 0.016); ctx.restore();
    D.line(t, 0, R + h * 0.08, col(F.needle), Math.max(1.4, h * 0.012));
    for (const y of [0.8, 0.84, 0.88]) { ctx.fillStyle = col(F.lines, 0.9 * lit); ctx.fillRect(0, h * y, w, Math.max(1, h * 0.009)); }
    ctx.fillStyle = ink; ctx.font = `700 ${Math.max(8, h * 0.055)}px ${font}`; ctx.textAlign = 'left';
    ctx.fillText(m.ch ? 'R' : 'L', h * 0.07, h * 0.73);
    const e = ctx.createLinearGradient(0, 0, 0, h * 0.18);  // the panel's shade over the top of the window
    e.addColorStop(0, col(F.shade, 0.55)); e.addColorStop(1, col(F.shade, 0));
    ctx.fillStyle = e; ctx.fillRect(0, 0, w, h);
    ctx.restore();
    ctx.strokeStyle = col(F.rim); ctx.lineWidth = Math.max(1.5, h * 0.012); _round(ctx, w, h, r); ctx.stroke();
  }

  function _studio(ctx, w, h, m, dark) {
    const F = dark ? M.dark : M.light, font = 'Montserrat, system-ui, sans-serif';
    const lit = dark ? 0.55 + 0.45 * m.light : 0.35 + 0.65 * m.light, r = Math.min(10, h * 0.06);
    ctx.save(); _round(ctx, w, h, r); ctx.clip();
    if (dark) { ctx.fillStyle = col(F.card); ctx.fillRect(0, 0, w, h); } else {
      const g = ctx.createLinearGradient(0, 0, 0, h);
      [0, 0.3, 0.62, 0.74, 1].forEach((q, i) => g.addColorStop(q, grey(Math.round(F.card[i] * lit))));
      ctx.fillStyle = g; ctx.fillRect(0, 0, w, h);
      const e = ctx.createRadialGradient(w / 2, h * 0.7, h * 0.3, w / 2, h * 0.6, w * 0.7);
      e.addColorStop(0, col(F.bright, 0.22)); e.addColorStop(1, col(F.shadow, 0.2));
      ctx.fillStyle = e; ctx.fillRect(0, 0, w, h);
    }
    const ink = col(F.ink, lit), red = col(F.red, lit);
    const px = w / 2, py = h * 0.985, R = h * 0.7, D = _dial(ctx, { px, py, swing: 47 });
    const t0 = m.travel(0), gap = h * 0.026, thin = Math.max(1, h * 0.006);
    D.arc(0, t0, R, ink, thin); D.arc(0, t0, R - gap, ink, thin); D.line(0, R - gap, R + h * 0.05, ink, thin);
    D.arc(t0, 1, R - gap / 2, red, gap + thin);
    for (const [db, l] of FINE) {
      const t = m.travel(db), c = db >= 0 ? red : ink;
      D.line(t, R, R + h * (l ? 0.062 : 0.042), c, Math.max(1, h * (l ? 0.009 : 0.006)));
      if (l) D.text(t, R + h * 0.105, l, c, `600 ${Math.max(8, h * 0.058)}px ${font}`);
    }
    for (const p of [0, 20, 40, 60, 80, 100]) {  // percent of the level at 0 dB, under the line
      const t = p ? m.travel(20 * Math.log10(p / 100)) : 0;
      D.line(t, R - gap, R - gap - h * 0.026, ink, thin);
      if (p !== 80) D.text(t, R - gap - h * 0.058, p === 100 ? '100%' : String(p), ink, `500 ${Math.max(6, h * 0.036)}px ${font}`);
    }
    D.text(-0.085, R + h * 0.02, '\u2212', ink, `500 ${h * 0.1}px ${font}`, 0.6);
    if (m.lamp > 0.02) { ctx.save(); ctx.shadowColor = red; ctx.shadowBlur = h * 0.06 * m.lamp; }  // the peak: the plus lights
    D.text(1.075, R + h * 0.02, '+', red, `${m.lamp > 0.02 ? 800 : 500} ${h * 0.1}px ${font}`, 0.6);
    if (m.lamp > 0.02) ctx.restore();
    const t = Math.max(-0.02, m.x);
    if (!dark) { ctx.save(); ctx.translate(-h * 0.014, h * 0.012); D.line(t, 0, R + h * 0.09, col(F.shadow, 0.22), h * 0.016); ctx.restore(); }
    D.line(t, 0, R + h * 0.1, col(F.needle), Math.max(1.5, h * 0.012));
    const hub = ctx.createConicGradient(0.4, px, py);  // a turned metal hub
    [0, 0.12, 0.3, 0.5, 0.62, 0.8, 1].forEach((q, i) => {
      const v = F.hub[i % 5];
      hub.addColorStop(q, dark ? WaxDesign.color(`${Math.round(v * 0.86)} ${Math.round(v * 0.93)} ${v}`) : grey(v));
    });
    ctx.beginPath(); ctx.arc(px, py, h * 0.085, 0, Math.PI * 2); ctx.fillStyle = hub; ctx.fill();
    if (!dark) { ctx.beginPath(); ctx.arc(px, py, h * 0.036, 0, Math.PI * 2); ctx.fillStyle = col(F.eye); ctx.fill(); }
    ctx.fillStyle = ink; ctx.font = `600 ${Math.max(8, h * 0.05)}px ${font}`; ctx.textAlign = 'left'; ctx.textBaseline = 'middle';
    ctx.fillText(m.ch ? 'R' : 'L', h * 0.07, h * 0.92);
    ctx.restore();
    if (dark) { ctx.strokeStyle = col(F.rim); ctx.lineWidth = 1; _round(ctx, w - 0, h, r); ctx.stroke(); }  // the screen's edge: the frame shows
  }

  // the pixel dial: drawn on a canvas of about 76 pixels in height, then shown enlarged without smoothing
  const _small = [];
  function _pixel(ctx, w, h, m) {
    const F = M.pixel;
    const cell = h / 76 < 1.8 ? h / 76 : Math.round(h / 76), W = Math.ceil(w / cell), H = Math.ceil(h / cell);
    const s = (_small[m.ch] ||= document.createElement('canvas'));
    s.width = W; s.height = H;
    const x = s.getContext('2d', { willReadFrequently: true });
    x.fillStyle = col(F.panel); x.fillRect(0, 0, W, H);
    const dot = (a, b, c) => { x.fillStyle = c; x.fillRect(Math.round(a), Math.round(b), 1, 1); };
    const seg = (a, b, c2, d, c) => {
      const k = Math.ceil(Math.max(Math.abs(c2 - a), Math.abs(d - b))) || 1;
      for (let i = 0; i <= k; i++) dot(a + ((c2 - a) * i) / k, b + ((d - b) * i) / k, c);
    };
    const ink = col(F.ink), red = col(F.red), bx = Math.floor(W / 2), by = H - 8, R = H * 0.6;
    const D = _dial(x, { px: bx, py: by, swing: 50 }), t0 = m.travel(0);
    for (let i = 0; i <= 400; i++) {
      const t = i / 400, hot = t >= t0;
      const [a, b] = D.at(t, R); dot(a, b, hot ? red : ink);
      if (hot) for (const k of [1, 2]) { const [p, q] = D.at(t, R - k); dot(p, q, red); }
    }
    for (const [db, l] of FINE) {
      if ((!l && db > -10) || db === 3) continue;
      const t = m.travel(db);
      const [a, b] = D.at(t, R);
      const [e, f] = D.at(t, R + (l ? 4 : 2));
      seg(a, b, e, f, db >= 0 ? red : ink);
    }
    // figures in the pixel font, each pixel of it a cell (half lit or more: on)
    const word = (str, a, b, c) => {
      const o = document.createElement('canvas'); o.width = str.length * 8 + 2; o.height = 10;
      const y = o.getContext('2d', { willReadFrequently: true });
      y.font = '8px "Press Start 2P", monospace'; y.textBaseline = 'top'; y.fillStyle = ink; y.fillText(str, 0, 1);
      const d = y.getImageData(0, 0, o.width, 10).data;
      for (let j = 0; j < 10; j++) for (let i = 0; i < o.width; i++) if (d[(j * o.width + i) * 4 + 3] > 127) dot(a - str.length * 4 + i, b - 5 + j, c);
    };
    for (const [db, l] of [[-40, '40'], [-20, '20'], [-10, '10'], [0, '0']]) {
      const [a, b] = D.at(m.travel(db), R + 10);
      word(l, a, b, db >= 0 ? red : ink);
    }
    const [nx, ny] = D.at(Math.max(-0.02, m.x), R + 2);
    seg(bx, by, nx, ny, ink); seg(bx + 1, by, nx + 1, ny, ink);
    x.fillStyle = ink;
    for (const [r, k] of [[0, 4], [1, 4], [2, 3], [3, 2]]) { x.fillRect(bx - k, by - r, k * 2 + 1, 1); x.fillRect(bx - k, by + r, k * 2 + 1, 1); }
    x.fillStyle = col(F.key); x.fillRect(4, H - 15, 11, 10); x.fillStyle = col(F.keyEdge); x.fillRect(4, H - 5, 11, 1);  // the channel on a key
    word(m.ch ? 'R' : 'L', 10, H - 10, col(F.keyInk));
    x.fillStyle = m.lamp > 0.05 ? red : col(F.off); x.fillRect(W - 10, 5, 5, 5);  // the peak lamp
    ctx.imageSmoothingEnabled = false;
    ctx.drawImage(s, 0, 0, W, H, 0, 0, w, h);
    ctx.imageSmoothingEnabled = true;
  }

  // ── the look, when a theme has two ──
  const LOOKS = ['dark', 'light'];
  const KEY = 'wp.meterLook';
  const root = document.documentElement;
  const look = () => (LOOKS.includes(root.dataset.meters) ? root.dataset.meters : LOOKS[0]);
  /** The faces the shown theme offers (none: one only, its own). */
  const choice = () => (WaxDesign.token(null, 'meter-choice') || 'none').split(/\s+/).filter(f => f !== 'none');

  /** Shows a look and remembers it in this browser; the meters are drawn again (the theme's event: nowplaying.js, settings.js). */
  function setLook(id) {
    if (!LOOKS.includes(id)) id = LOOKS[0];
    try { localStorage.setItem(KEY, id); } catch (e) { /* private mode */ }
    if (root.dataset.meters === id) return;
    root.dataset.meters = id;
    document.dispatchEvent(new CustomEvent('wx-themechange', { detail: { theme: WaxDesign.theme(), meters: id } }));
  }
  try { root.dataset.meters = LOOKS.includes(localStorage.getItem(KEY)) ? localStorage.getItem(KEY) : LOOKS[0]; } catch (e) { root.dataset.meters = LOOKS[0]; }

  /** Draws `face` if it is one of these; false for the faces of nowplaying.js. */
  function draw(face, ctx, w, h, m) {
    if (face === 'amber' || face === 'silver') _window(ctx, w, h, m, M[face]);
    else if (face === 'light' || face === 'dark') _studio(ctx, w, h, m, face === 'dark');
    else if (face === 'pixel') _pixel(ctx, w, h, m);
    else return false;
    return true;
  }

  return { names: NAMES, draw, looks: LOOKS, look, setLook, choice };
})();
