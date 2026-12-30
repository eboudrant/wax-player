// wax-design: the theme switch, the text size, and the tokens for code that draws (canvas).
// Load it in <head>, after tokens.css and the theme files: it puts the saved theme and text size on <html>
// before the first paint. The themes' fonts are in fonts.css: a browser fetches only those of the theme shown.
//   WaxDesign.themes                     [{ id, name }]: one per file in themes/ (tokens.css holds the roles they start from)
//   WaxDesign.theme()                    the theme shown
//   WaxDesign.apply('blue-glow')         shows a theme and its fonts, remembers it in this browser ({ save: false }: not),
//                                        fires 'wx-themechange' on document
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
    { id: 'wax', name: 'Wax' },
    { id: 'blue-glow', name: 'Blue glow' },
    { id: 'silver-hifi', name: 'Silver hifi' },
    { id: 'black-hifi', name: 'Black hifi' },
    { id: 'graphite', name: 'Graphite' },
    { id: 'pixel', name: 'Pixel' },
  ];
  // per browser, not per theme: an iPad in the hand and a screen across the room need different sizes
  const TEXT_SIZES = [
    { id: 'small', name: 'Small', scale: 0.9 },
    { id: 'default', name: 'Default', scale: 1 },
    { id: 'large', name: 'Large', scale: 1.15 },
    { id: 'larger', name: 'Larger', scale: 1.3 },
  ];
  const root = document.documentElement;
  const DEFAULT = 'black-hifi';  // what a browser shows before it hears of a choice, or for a name it does not know
  const RENAMED = { warm: DEFAULT, ember: DEFAULT, 'silver-face': 'silver-hifi', 'black-face': 'black-hifi' };  // themes that are gone, or named anew
  const known = id => THEMES.some(t => t.id === id);
  const current = id => RENAMED[id] || id;
  const store = (key, value) => { try { localStorage.setItem(key, value); } catch (e) { /* private mode */ } };
  const stored = key => { try { return localStorage.getItem(key); } catch (e) { return null; } };

  function token(el, name) {
    return getComputedStyle(el || root).getPropertyValue(`--wx-${name}`).trim();
  }

  function color(channels, alpha = 1) {
    return `rgba(${String(channels).trim().split(/\s+/).join(', ')}, ${alpha})`;
  }

  function theme() {
    return known(root.dataset.theme) ? root.dataset.theme : DEFAULT;
  }

  /** The browser's own bar (and the Home Screen app's) in the colour of the top of the page. */
  function _barColor() {
    const meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.content = color(token(root, 'browser-bar'));
    lookAgain();
  }

  /** What stands at that edge, when nothing shows through it (a black screen over a white page), else the page. */
  function _colorAt(edge) {
    let el = document.elementFromPoint(innerWidth / 2, edge === 'top' ? 1 : innerHeight - 1);
    for (; el; el = el.parentElement) {
      const css = getComputedStyle(el);
      if (css.position === 'fixed' && /^rgb\(/.test(css.backgroundColor)) return css.backgroundColor;
    }
    return 'rgb(var(--wx-bg))';
  }

  let _strips = null;
  const _lookLater = () => lookAgain();
  /** Safari on a phone or tablet asks nobody for the colour of its bars: it takes the one at the edge of the page when something new is there, and
   *  keeps it, whatever the page does since (another theme, a dialog that was over the page and closed). So something new is there for a moment:
   *  a thin strip at the edge, in the colour of what is there. */
  function lookAgain(edges = ['top', 'bottom']) {
    if (navigator.standalone !== false || !document.body || _strips) return;  // only there it is false: elsewhere it is not known, and the Home Screen app has no bars
    if (document.hidden) {
      document.addEventListener('visibilitychange', _lookLater, { once: true });
      return;
    }
    _strips = edges.map(edge => {
      const strip = document.createElement('div');
      strip.className = 'wx-edge';
      strip.setAttribute('aria-hidden', 'true');
      strip.style.cssText = `position:fixed;left:0;right:0;${edge}:0;height:${edge === 'top' ? 12 : 4}px;z-index:9999;pointer-events:none;background:${_colorAt(edge)}`;
      document.body.append(strip);
      return strip;
    });
    setTimeout(() => {
      _strips.forEach(strip => strip.remove());
      _strips = null;
    }, 250);
  }

  function apply(id, { save = true } = {}) {
    id = current(id);
    if (!known(id)) id = DEFAULT;
    if (save) store(KEY, id);
    if (id === theme() && root.dataset.theme) return;
    root.dataset.theme = id;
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
  // and this browser's text size
  const saved = stored(KEY);
  root.dataset.theme = known(current(saved)) ? current(saved) : DEFAULT;
  _showTextSize(textSize());
  document.addEventListener('DOMContentLoaded', _barColor);
  // a theme may have two faces, black and white, after the device's own setting (themes/wax.css): the CSS changes by itself
  matchMedia('(prefers-color-scheme: light)').addEventListener('change', () => {
    _barColor();
    document.dispatchEvent(new CustomEvent('wx-themechange', { detail: { theme: theme() } }));
  });

  window.WaxDesign = { themes: THEMES, theme, apply, textSizes: TEXT_SIZES, textSize, setTextSize, token, color, lookAgain };
})();
