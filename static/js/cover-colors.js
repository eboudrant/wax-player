// A hint of the cover's colour, over the theme's own: the background of the player bar and of the Now Playing screen, and what is written on
// the album's details (the square turned over). The buttons, the progress, the volume, the meters and the heart keep the theme's colours.
// The server says the colour of a cover once it knows it (track.cover_color, server/covercolors.py), and how much this profile wants
// (status.cover_colors: off, slight or more; an older server says nothing: off). Text keeps 4.5:1 against what is behind it.
// The sums first: every client does the same ones (shared/cases/cover-colors.json); then the page.
const CoverColors = (() => {
  // ── the sums, in OKLCH: L is the lightness, C how colourful, h the hue ──
  const lin = c => (c /= 255) <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  const enc = c => 255 * (c <= 0.0031308 ? 12.92 * c : 1.055 * c ** (1 / 2.4) - 0.055);
  const RAD = Math.PI / 180;

  function toLch([r, g, b]) {
    r = lin(r); g = lin(g); b = lin(b);
    const l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
    const m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
    const s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
    const x = 1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s, y = 0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s;
    return { L: 0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s, C: Math.hypot(x, y), h: (Math.atan2(y, x) / RAD + 360) % 360 };
  }

  function _linear({ L, C, h }) {
    const x = C * Math.cos(h * RAD), y = C * Math.sin(h * RAD);
    const l = (L + 0.3963377774 * x + 0.2158037573 * y) ** 3, m = (L - 0.1055613458 * x - 0.0638541728 * y) ** 3, s = (L - 0.0894841775 * x - 1.291485548 * y) ** 3;
    return [4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s, -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s, -0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s];
  }

  /** A colour the screen can show: less colourful until it can. */
  function toRgb({ L, C, h }) {
    let v = _linear({ L, C, h });
    while (C > 0 && v.some(x => x < -0.0005 || x > 1.0005)) { C = Math.max(0, C - 0.004); v = _linear({ L, C, h }); }
    return v.map(x => Math.round(enc(Math.min(1, Math.max(0, x)))));
  }

  const _lum = ([r, g, b]) => 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b);
  const contrast = (a, b) => { const x = _lum(a), y = _lum(b); return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05); };
  const READABLE = 4.6;  // a little over the 4.5:1 asked of small text

  // how colourful a background may be, on a dark theme and on a light one; how much lighter it makes a nearly black one; the text's part
  const LEVELS = { slight: { dark: 0.036, light: 0.019, lift: 0.036, ink: 1 }, more: { dark: 0.062, light: 0.034, lift: 0.06, ink: 1.3 } };
  // what is written on the album's details, and how colourful each may be
  const INKS = { 'on-surface': 0.1, 'on-surface-v': 0.05, outline: 0.06, primary: 0.12, 'primary-dim': 0.12 };
  const SURFACES = ['surface-low', 'surface', 'surface-high', 'surface-top'];

  /** What is behind: the theme's own background moved to the cover's hue. What is written on it (`texts`) stays readable. */
  function tint(base, seed, level, texts) {
    const b = toLch(base), dark = b.L < 0.6, k = LEVELS[level], most = dark ? k.dark : k.light;
    const C = Math.min(most, seed.C * 0.75), c = { L: dark ? (b.L < 0.3 ? b.L + k.lift * C / most : b.L) : b.L - 0.012, C, h: seed.h };
    let v = toRgb(c);
    for (let i = 0; i < 60 && texts.some(t => contrast(t, v) < READABLE); i++) { c.L += dark ? -0.004 : 0.004; v = toRgb(c); }
    return v;
  }

  /** What is written: about as light as the theme writes it, in the cover's hue; `most`: how colourful, `back`: what is behind. */
  function ink(from, seed, level, most, back) {
    const p = toLch(from), light = p.L > 0.5;
    most *= LEVELS[level].ink;
    const c = { L: light ? Math.min(p.L, 0.93) : p.L, C: Math.min(most, Math.max(most * 0.55, seed.C)), h: seed.h };  // 0.93: no room for a colour near white
    let v = toRgb(c);
    for (let i = 0; i < 80 && contrast(v, back) < READABLE; i++) { c.L += light ? 0.006 : -0.006; v = toRgb(c); }
    return v;
  }

  const fromHex = hex => [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16));

  /** The colours of a part of the page, from the theme's (`tokens`: name -> [r, g, b]), or null: nothing to add.
   *  `base`: the theme's colour behind (the bar's surface, the screen's bg). { back, surfaces: {name: rgb}, card: {name: rgb} } */
  function look(tokens, base, color, level) {
    if (!color || !LEVELS[level]) return null;
    const seed = toLch(fromHex(color)), written = [tokens['on-surface'], tokens['on-surface-v']];
    const surfaces = Object.fromEntries(SURFACES.map(n => [n, tint(tokens[n], seed, level, written)]));
    return {
      back: tint(tokens[base], seed, level, [...written, tokens.outline]),
      surfaces,
      card: Object.fromEntries(Object.entries(INKS).map(([n, most]) => [n, ink(tokens[n], seed, level, most, surfaces['surface-low'])])),
    };
  }

  // ── the page ──
  const NAMES = [{ id: 'off', name: 'Off' }, { id: 'slight', name: 'Slight' }, { id: 'more', name: 'More' }];
  const KEY = 'wp.coverColors';
  let level = 'off', track = null, shown = '';
  if (typeof document !== 'undefined') try { level = LEVELS[localStorage.getItem(KEY)] ? localStorage.getItem(KEY) : 'off'; } catch (e) { /* private mode */ }  // until the first status

  const READ = [...SURFACES, ...Object.keys(INKS), 'bg'];
  const _set = (el, colors) => Object.entries(colors).forEach(([n, v]) => el.style.setProperty(`--wx-${n}`, v.join(' ')));
  const _clear = (el, names) => names.forEach(n => el.style.removeProperty(`--wx-${n}`));

  function _place(el, base) {
    _clear(el, SURFACES);  // the theme's own again, to read them
    const tokens = Object.fromEntries(READ.map(n => [n, WaxDesign.token(el, n).split(/\s+/).map(Number)]));
    const colors = look(tokens, base, track?.cover_color, level);
    if (colors) {
      el.style.setProperty('--wp-cover-back', colors.back.join(' '));  // left there without one: it fades out in its colour
      _set(el, colors.surfaces);
    }
    el.toggleAttribute('data-cover-color', !!colors);
    return colors;
  }

  function _show(force = false) {
    const full = document.getElementById('np-full'), details = document.getElementById('npf-details');
    if (!full) return;
    // the tint takes the place of the cover itself, blurred; for another source (a radio) nobody says a colour: its picture stays
    full.classList.toggle('cover-tint', level !== 'off' && track?.cover_color !== undefined);
    const key = [level, track?.cover_color || '', WaxDesign.theme()].join();
    if (key === shown && !force) return;
    shown = key;
    _place(document.getElementById('now-playing'), 'surface');
    _clear(details, [...Object.keys(INKS), 'npf-album', 'npf-album-hover']);
    const colors = _place(full, 'bg');
    if (colors) _set(details, { ...colors.card, 'npf-album': colors.card['primary-dim'], 'npf-album-hover': colors.card.primary });
  }

  /** What plays now (player.js, at each answer). */
  function update(t) { track = t || null; _show(); }

  /** How much, chosen here or on another page; kept in this browser for the next first look. */
  function setLevel(id) {
    if (!NAMES.some(n => n.id === id)) id = 'off';
    try { localStorage.setItem(KEY, id); } catch (e) { /* private mode */ }
    if (id === level) return;
    level = id;
    _show();
  }

  if (typeof document !== 'undefined') document.addEventListener('wx-themechange', () => _show(true));

  return { names: NAMES, level: () => level, setLevel, update, look, contrast, fromHex };
})();

if (typeof module !== 'undefined') module.exports = CoverColors;
