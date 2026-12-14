// wax-design: the theme switch, and the tokens for code that draws (canvas).
// Load it in <head>, after tokens.css and the theme files: it puts the saved theme on <html> before the first paint.
//   WaxDesign.themes                     [{ id, name }]: Warm (tokens.css) and one per file in themes/
//   WaxDesign.theme()                    the theme shown
//   WaxDesign.apply('blue-glow')         shows a theme, remembers it in this browser, fires 'wx-themechange' on document
//   WaxDesign.token(el, 'wave-played')   the value of --wx-wave-played on an element, trimmed ("253 220 177")
//   WaxDesign.color('253 220 177', 0.5)  a colour a canvas takes: "rgba(253, 220, 177, 0.5)"
(function () {
  const KEY = 'wax-design-theme';
  const THEMES = [
    { id: 'warm', name: 'Warm' },
    { id: 'blue-glow', name: 'Blue glow' },
    { id: 'ember', name: 'Ember' },
  ];
  const root = document.documentElement;
  const known = id => THEMES.some(t => t.id === id);

  function token(el, name) {
    return getComputedStyle(el || root).getPropertyValue(`--wx-${name}`).trim();
  }

  function color(channels, alpha = 1) {
    return `rgba(${String(channels).trim().split(/\s+/).join(', ')}, ${alpha})`;
  }

  function theme() {
    return known(root.dataset.theme) ? root.dataset.theme : 'warm';
  }

  /** The browser's own bar (and the Home Screen app's) in the theme's background. */
  function _barColor() {
    const meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.content = color(token(root, 'bg'));
  }

  function apply(id) {
    if (!known(id)) id = 'warm';
    try { localStorage.setItem(KEY, id); } catch (e) { /* private mode: the server's choice comes with the next status */ }
    if (id === theme() && root.dataset.theme) return;
    root.dataset.theme = id;
    _barColor();
    document.dispatchEvent(new CustomEvent('wx-themechange', { detail: { theme: id } }));
  }

  // before the first paint: the theme this browser saw last (the server's choice follows with the page's first status)
  let saved = null;
  try { saved = localStorage.getItem(KEY); } catch (e) { /* none */ }
  root.dataset.theme = known(saved) ? saved : 'warm';
  if (root.dataset.theme !== 'warm') document.addEventListener('DOMContentLoaded', _barColor);

  window.WaxDesign = { themes: THEMES, theme, apply, token, color };
})();
