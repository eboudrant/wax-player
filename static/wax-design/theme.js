// wax-design: the theme switch, its fonts, the text size, and the tokens for code that draws (canvas).
// Load it in <head>, after tokens.css and the theme files: it puts the saved theme and text size on <html> and asks for
// the theme's web fonts before the first paint.
//   WaxDesign.themes                     [{ id, name }]: Warm (tokens.css) and one per file in themes/
//   WaxDesign.theme()                    the theme shown
//   WaxDesign.apply('blue-glow')         shows a theme and its fonts, remembers it in this browser ({ save: false }: not),
//                                        fires 'wx-themechange' on document
//   WaxDesign.loadFonts(el)              the web fonts of the theme an element is in (--wx-font-source), once
//   WaxDesign.textSizes                  [{ id, name, scale }]
//   WaxDesign.textSize()                 the text size of this browser
//   WaxDesign.setTextSize('large')       every text times its scale (--wx-text-scale), remembered in this browser,
//                                        fires 'wx-textsizechange' on document
//   WaxDesign.token(el, 'wave-played')   the value of --wx-wave-played on an element, trimmed ("253 220 177")
//   WaxDesign.color('253 220 177', 0.5)  a colour a canvas takes: "rgba(253, 220, 177, 0.5)"
(function () {
  const KEY = 'wax-design-theme';
  const SIZE_KEY = 'wax-design-text-size';
  const THEMES = [
    { id: 'warm', name: 'Warm' },
    { id: 'blue-glow', name: 'Blue glow' },
    { id: 'ember', name: 'Ember' },
  ];
  // per browser, not per theme: an iPad in the hand and a screen across the room need different sizes
  const TEXT_SIZES = [
    { id: 'small', name: 'Small', scale: 0.9 },
    { id: 'default', name: 'Default', scale: 1 },
    { id: 'large', name: 'Large', scale: 1.15 },
    { id: 'larger', name: 'Larger', scale: 1.3 },
  ];
  const FONTS = 'https://fonts.googleapis.com/css2?';
  const root = document.documentElement;
  const known = id => THEMES.some(t => t.id === id);
  const store = (key, value) => { try { localStorage.setItem(key, value); } catch (e) { /* private mode */ } };
  const stored = key => { try { return localStorage.getItem(key); } catch (e) { return null; } };

  function token(el, name) {
    return getComputedStyle(el || root).getPropertyValue(`--wx-${name}`).trim();
  }

  function color(channels, alpha = 1) {
    return `rgba(${String(channels).trim().split(/\s+/).join(', ')}, ${alpha})`;
  }

  function theme() {
    return known(root.dataset.theme) ? root.dataset.theme : 'warm';
  }

  // ── fonts: each theme names its web fonts (--wx-font-source, Google Fonts families); only the ones shown are asked for ──
  const _asked = new Set();
  function loadFonts(el) {
    const source = token(el, 'font-source').replace(/^["']|["']$/g, '');
    if (!source || _asked.has(source)) return;
    _asked.add(source);
    const link = document.createElement('link');
    link.rel = 'stylesheet';
    link.href = `${FONTS}${source}&display=swap`;
    link.dataset.wxFonts = '';
    document.head.appendChild(link);
  }

  /** The browser's own bar (and the Home Screen app's) in the theme's background. */
  function _barColor() {
    const meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.content = color(token(root, 'bg'));
  }

  function apply(id, { save = true } = {}) {
    if (!known(id)) id = 'warm';
    if (save) store(KEY, id);
    if (id === theme() && root.dataset.theme) return;
    root.dataset.theme = id;
    loadFonts(root);
    _barColor();
    document.dispatchEvent(new CustomEvent('wx-themechange', { detail: { theme: id } }));
  }

  // ── text size ──
  function textSize() {
    const id = stored(SIZE_KEY);
    return TEXT_SIZES.some(s => s.id === id) ? id : 'default';
  }

  function _showTextSize(id) {
    const size = TEXT_SIZES.find(s => s.id === id) || TEXT_SIZES[1];
    if (size.scale === 1) root.style.removeProperty('--wx-text-scale');
    else root.style.setProperty('--wx-text-scale', String(size.scale));
  }

  function setTextSize(id) {
    if (!TEXT_SIZES.some(s => s.id === id)) id = 'default';
    store(SIZE_KEY, id);
    _showTextSize(id);
    document.dispatchEvent(new CustomEvent('wx-textsizechange', { detail: { size: id } }));
  }

  // before the first paint: the theme this browser saw last (the server's choice follows with the page's first status),
  // its fonts, and this browser's text size
  const saved = stored(KEY);
  root.dataset.theme = known(saved) ? saved : 'warm';
  loadFonts(root);
  _showTextSize(textSize());
  if (root.dataset.theme !== 'warm') document.addEventListener('DOMContentLoaded', _barColor);

  window.WaxDesign = { themes: THEMES, theme, apply, loadFonts, textSizes: TEXT_SIZES, textSize, setTextSize, token, color };
})();
