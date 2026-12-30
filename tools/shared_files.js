// Makes the files of shared/ that come from elsewhere: themes.json from static/wax-design, examples/ from the demo's fake API.
//   node tools/shared_files.js           writes them
// tests/shared.test.js says when they are out of date.
process.env.TZ = 'UTC';  // the same files on every machine: the demo's backups are made at night, by the local clock
const fs = require('node:fs');
const path = require('node:path');
const { withSettings } = require('./fake_settings.js');
const CoverColors = require('../static/js/cover-colors.js');
const { withUpdates } = require('./fake_updates.js');

const ROOT = path.join(__dirname, '..');
const DESIGN = path.join(ROOT, 'static/wax-design');
const SHARED = path.join(ROOT, 'shared');
const read = (...p) => fs.readFileSync(path.join(...p), 'utf8');

// ── themes ───────────────────────────────────────────────

/** [{ selector, tokens }] of a CSS file that only sets --wx- properties. */
function rules(css) {
  return [...css.replace(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^}]*)\}/g)].map(([, selector, body]) => ({
    selector: selector.trim(),
    tokens: Object.fromEntries([...body.matchAll(/--wx-([\w-]+):\s*([^;]+);/g)].map(([, k, v]) => [k, v.trim()])),
  }));
}

/** The rules for a device in its light setting: a theme with two faces has them (themes/wax.css). */
const LIGHT = /@media \(prefers-color-scheme: light\) \{\n([\s\S]*?)\n\}/g;
const lightRules = css => [...css.matchAll(LIGHT)].flatMap(m => rules(m[1]));

/** What a browser works out for one element: var() replaced, from the same element's values. */
function resolved(tokens) {
  const value = (v, depth = 0) => {
    if (depth > 9) throw new Error(`a token leads to itself: ${v}`);
    return v.replace(/var\(--wx-([\w-]+)\)/g, (_, k) => {
      if (!(k in tokens)) throw new Error(`no token --wx-${k}`);
      return value(tokens[k], depth + 1);
    });
  };
  return Object.fromEntries(Object.entries(tokens).map(([k, v]) => [k, value(v)]));
}

const COLORS = ['bg', 'surface-low', 'surface', 'surface-high', 'surface-top', 'scrim', 'on-scrim', 'browser-bar', 'on-surface', 'on-surface-v', 'outline',
  'outline-v', 'primary', 'primary-dim', 'primary-ctr', 'on-primary', 'danger', 'danger-soft', 'danger-strong', 'on-danger', 'success', 'warning', 'chart-finished', 'chart-skipped', 'chart-stopped'];
const RADII = ['sm', '', 'md', 'lg', 'panel', 'xl', '2xl', '3xl', 'full'];

const hex = channels => `#${channels.split(/\s+/).map(c => Number(c).toString(16).padStart(2, '0')).join('')}`;

function colors(tokens) {
  return Object.fromEntries(COLORS.map(name => {
    const channels = tokens[name].split(/\s+/).map(Number);
    if (channels.length !== 3 || channels.some(c => !(c >= 0 && c <= 255))) throw new Error(`${name} is not a colour: ${tokens[name]}`);
    return [name, `#${channels.map(c => c.toString(16).padStart(2, '0')).join('')}`];
  }));
}

function themes() {
  const js = read(DESIGN, 'theme.js');
  const list = [...js.matchAll(/\{ id: '([\w-]+)', name: '([^']+)' \}/g)].map(([, id, name]) => ({ id, name }));
  const styles = rules(read(DESIGN, '../styles.css'));
  const app = styles.filter(r => /^:root|^\[data-theme/.test(r.selector));
  const charts = r => Object.fromEntries(Object.entries(r.tokens).filter(([k]) => k.startsWith('chart-')));  // the app's own: of its other tokens, none is shared
  const onWhite = lightRules(read(DESIGN, '../styles.css'));
  const base = Object.assign({}, ...rules(read(DESIGN, 'tokens.css')).map(r => r.tokens), ...app.filter(r => r.selector.startsWith(':root')).map(charts));
  const family = v => v.split(',')[0].replace(/["']/g, '').trim();
  const people = Object.entries(resolved(base)).filter(([k]) => k.startsWith('person-')).map(([k, v]) => [k.slice(7), hex(v)]);
  return {
    on_person: hex(resolved(base)['on-person']),  // the letter on them
    people: Object.fromEntries(people),  // the colours of the people who listen, the same in every theme
    default: js.match(/const DEFAULT = '([\w-]+)'/)[1],
    themes: list.map(({ id, name }) => {
      const css = read(DESIGN, 'themes', `${id}.css`), own = rules(css.replace(LIGHT, '')), white = lightRules(css);
      const page = list => list.filter(r => r.selector.split(',')[0] === `[data-theme="${id}"]`).map(r => r.tokens);  // a rule may name the page and its parts
      const start = { ...base, ...Object.assign({}, ...app.filter(r => r.selector.includes(`"${id}"`)).map(charts)) };
      const partsOn = tokens => {  // the colours of the charts begin anew in each part (styles.css)
        const parts = {};
        for (const r of own) for (const [, part] of r.selector.matchAll(/\[data-wx-part="(\w+)"\]/g)) parts[part] = colors(resolved({ ...tokens, ...charts({ tokens: start }), ...r.tokens }));
        return parts;
      };
      const t = resolved(Object.assign(start, ...page(own)));
      const light = white.length ? resolved(Object.assign({}, start, ...onWhite.filter(r => r.selector.includes(`"${id}"`)).map(charts), ...page(white))) : null;
      // of the app's own rules, the last one that names this theme (or all) says the look of its meters; it may have two
      const look = Object.assign({}, ...styles.filter(r => !r.selector.includes('data-meters=') && (r.selector.startsWith(':root') || r.selector.includes(`"${id}"`))).map(r => r.tokens));
      const faces = (look['meter-choice'] === 'none' ? look['meter-face'] : look['meter-choice']).split(/\s+/);
      return {
        id, name, light: t['color-scheme'] === 'light', scale: Number(t['theme-scale']),
        fonts: { headline: family(t['font-headline']), body: family(t['font-body']), label: family(t['font-label']), headline_adjust: parseFloat(t['font-headline-adjust']) || 0 },
        radii: Object.fromEntries(RADII.map(r => [r || 'base', parseFloat(t[r ? `radius-${r}` : 'radius'])])),
        meters: faces,  // the looks of its VU meters: the first is the one it starts with
        colors: colors(t),
        parts: partsOn(t),  // a part of the app with colours of its own: chrome (the bars), bar (the player's), now (Now Playing)
        // a theme with two faces: the one above for a device in its dark setting, this one for the light setting
        ...(light && { light_face: { light: light['color-scheme'] === 'light', colors: colors(light), parts: partsOn(light) } }),
      };
    }),
  };
}

// ── the cover's colour ───────────────────────────────────

/** What static/js/cover-colors.js makes of a few covers on every theme: every client makes the same. */
function coverColors() {
  const toHex = rgb => `#${rgb.map(c => c.toString(16).padStart(2, '0')).join('')}`;
  const hexes = o => Object.fromEntries(Object.entries(o).map(([k, v]) => [k, toHex(v)]));
  const cases = [];
  for (const { id, colors: main, parts } of themes().themes) {
    for (const [part, base] of [['bar', 'surface'], ['now', 'bg']]) {
      const tokens = Object.fromEntries(Object.entries(parts[part] || main).map(([k, v]) => [k, CoverColors.fromHex(v)]));
      for (const [cover, level] of [['#3f5f9e', 'slight'], ['#c4452f', 'slight'], ['#3f5f9e', 'more'], ['#8f8a78', 'more']]) {
        const l = CoverColors.look(tokens, base, cover, level);
        cases.push({ theme: id, part, base, cover, level, back: toHex(l.back), surfaces: hexes(l.surfaces), card: hexes(l.card) });
      }
    }
  }
  return { about: "The theme's colours (themes.json, the part's own or the theme's) with a hint of the cover's: static/js/cover-colors.js look. No colour, or 'off': none.", cases };
}

// ── examples ─────────────────────────────────────────────

/** `HISTORY`: what was listened to, for the answers about it: [track, ended at, outcome, position]. */
function fakeApi(HISTORY = []) {
  const D = require('../demo/fake-data.js');
  const { createFakeApi } = require('../demo/fake-api.js');
  const now = () => D.NOW * 1000;
  const api = createFakeApi({ ...D, HISTORY }, null, now);
  api.handle('POST', '/api/settings/podcasts', new URLSearchParams(), { on: true });  // an experiment, off at first: the examples show it
  return withUpdates(withSettings(api), now);
}

/** { 'themes.json': text, 'examples/albums.json': text, ... } */
function made() {
  const D = require('../demo/fake-data.js');
  const quiet = fakeApi(), stats = fakeApi(D.listenHistory());
  const history = fakeApi(D.historyItems().reverse().map(h => [h.track_id, h.ended_at, h.outcome, h.position]));
  const out = { 'themes.json': themes(), 'cases/cover-colors.json': coverColors() };
  for (const [route, { example }] of Object.entries(JSON.parse(read(SHARED, 'api.json')).routes)) {
    const [path, query] = route.split('?');
    const r = (path.startsWith('/api/history') ? history : path.startsWith('/api/stats') ? stats : quiet).handle('GET', path, new URLSearchParams(query), {});
    if (r.status !== 200) throw new Error(`${route}: ${r.status}`);
    out[`examples/${example}`] = r.body;
  }
  return Object.fromEntries(Object.entries(out).map(([f, body]) => [f, `${JSON.stringify(body, null, 1)}\n`]));
}

if (require.main === module) {
  for (const [file, text] of Object.entries(made())) {
    fs.mkdirSync(path.dirname(path.join(SHARED, file)), { recursive: true });
    fs.writeFileSync(path.join(SHARED, file), text);
    console.log(`shared/${file}`);
  }
}

module.exports = { made, fakeApi, SHARED };
