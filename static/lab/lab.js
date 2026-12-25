// wax-design showcase: the header of every lab page (its pages, the theme to show them in), and pretend albums for the
// app's own templates. The lab's theme is its own: choosing one here does not change the app's.
const Lab = (() => {
  const PAGES = [
    ['index.html', 'Overview'],
    ['tokens.html', 'Tokens'],
    ['themes.html', 'Themes'],
    ['components.html', 'Components'],
    ['volume.html', 'Volume swipe'],
  ];
  const KEY = 'wax-design-lab-theme';

  function setTheme(id) {
    WaxDesign.apply(id, { save: false });  // its fonts too, the app's choice left alone
    try { localStorage.setItem(KEY, document.documentElement.dataset.theme); } catch (e) { /* private mode */ }
  }

  function header() {
    const here = location.pathname.split('/').pop() || 'index.html';
    const el = document.createElement('header');
    el.className = 'lab-header';
    el.innerHTML = `
      <a class="lab-brand" href="index.html"><b>wax-design</b><span id="lab-version"></span></a>
      <nav class="lab-nav">${PAGES.map(([href, name]) => `<a href="${href}" class="${href === here ? 'active' : ''}">${name}</a>`).join('')}</nav>
      <label class="lab-theme-pick">Theme
        <select id="lab-theme">${WaxDesign.themes.map(t => `<option value="${t.id}">${t.name}</option>`).join('')}</select>
      </label>`;
    document.body.prepend(el);
    const select = el.querySelector('#lab-theme');
    select.value = document.documentElement.dataset.theme;
    select.addEventListener('change', () => setTheme(select.value));
    fetch('../wax-design/VERSION').then(r => (r.ok ? r.text() : '')).then(v => { el.querySelector('#lab-version').textContent = v.trim() ? `v${v.trim()}` : ''; })
      .catch(() => {});
  }

  // the lab's own theme, before the first paint (theme.js put the app's there)
  let saved = null;
  try { saved = localStorage.getItem(KEY); } catch (e) { /* none */ }
  if (saved && WaxDesign.themes.some(t => t.id === saved)) WaxDesign.apply(saved, { save: false });
  document.addEventListener('DOMContentLoaded', header);

  // ── pretend albums: covers drawn here (no server, no image files) ──
  const COVERS = [
    ['#7a2e2e', '#f0a58a'], ['#3b3b3b', '#b5b5b5'], ['#4a1f5c', '#f19ac8'], ['#2f5d2f', '#c3ef8f'], ['#1f4f4a', '#95d4c4'],
    ['#24395e', '#7ea2e8'], ['#2b2a5e', '#9a9ae0'], ['#6b5320', '#e2c25a'],
  ];
  function cover(i) {
    const [a, b] = COVERS[i % COVERS.length];
    const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100"><defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0" stop-color="${a}"/><stop offset="1" stop-color="${b}"/></linearGradient></defs><rect width="100" height="100" fill="url(#g)"/>
      <circle cx="${30 + (i * 17) % 40}" cy="${35 + (i * 11) % 20}" r="${14 + (i * 5) % 14}" fill="#fff" fill-opacity="0.25"/>
      <rect x="10" y="78" width="${30 + (i * 13) % 40}" height="4" fill="#000" fill-opacity="0.3"/></svg>`;
    return `data:image/svg+xml,${encodeURIComponent(svg)}`;
  }
  const ALBUMS = [
    ['Orbit Songs', 'Astrid Vale', 2016, 'MP3'], ['Small Hours', 'June Okafor', 2012, 'MP3'], ['Neon Atlas', 'Kite Theory', 2020, 'FLAC 24/48'],
    ['Midnight Bakery', 'Lumen & Rye', 2009, 'FLAC 16/44.1'], ['Night Ferry', 'Mara Lindqvist', 2021, 'FLAC 24/96'],
    ['Paper Lanterns', 'The Quiet Harbour', 2019, 'FLAC 16/44.1'], ['Glass Weather', 'Odd Meridian', 2014, 'WAV'], ['Brass Coast', 'Sol Avenue', 2003, 'AIFF'],
  ].map(([title, artist, year, format], i) => ({ id: i + 1, title, artist, year, format, folder: `${artist}/${title}`, lab_cover: cover(i), track_count: 9 }));

  // ── a theme's parts (data-wx-part) in a panel of another theme than the page's: the page theme's rules for its parts
  // reach into the panel too. Each part takes the tokens it has in its own panel's theme alone, inline. ──
  let _names = null;
  function _tokenNames() {
    if (_names) return _names;
    _names = new Set();
    for (const sheet of document.styleSheets) {
      let rules;
      try { rules = sheet.cssRules; } catch (e) { continue; }  // another site's sheet (Tailwind, fonts)
      for (const rule of rules) if (rule.style) for (const prop of rule.style) if (prop.startsWith('--wx-')) _names.add(prop);
    }
    return _names;
  }
  function isolateParts(root) {
    const html = document.documentElement;
    const page = html.dataset.theme;
    const parts = [...root.querySelectorAll('[data-theme] [data-wx-part]')];
    for (const el of parts) for (const n of _tokenNames()) el.style.removeProperty(n);
    const values = parts.map(el => {
      html.dataset.theme = el.closest('[data-theme]').dataset.theme;  // as if the page were in the panel's theme
      const cs = getComputedStyle(el);
      return [..._tokenNames()].map(n => [n, cs.getPropertyValue(n)]);
    });
    html.dataset.theme = page;
    parts.forEach((el, i) => { for (const [n, v] of values[i]) if (v) el.style.setProperty(n, v); });
  }

  return { ALBUMS, cover, setTheme, isolateParts };
})();

// the app's templates ask for covers at /art/... (the server): here they are drawn
function artUrl(album) { return album.lab_cover || ''; }  // eslint-disable-line no-unused-vars
