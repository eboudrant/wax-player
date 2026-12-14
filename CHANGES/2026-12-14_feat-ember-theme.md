# feat: Ember, a second theme: a tube amp's glow on charcoal

## Intent
The first new theme on wax-design, after Blue glow.

Prompts summary:
- "Design a new theme": four directions shown (Ember, Phosphor, Paper, Velvet), then "Build Ember".

## Design
- `static/wax-design/themes/ember.css` sets the roles only: charcoal surfaces with a warm grey cast (`#141110` to
  `#362d27`), warm off-white text (`#f1e6dc`), a bright valve orange accent (`#ff9a52`) with dark brown on it
  (`#3a1700`). New palette entries in `tokens.css`: `char-*` and `tube-*`.
- Contrast (WCAG): text on the background 15.3, secondary text on surfaces 9.1, muted text on the background 5.4 (4.4
  on raised surfaces, as in Warm), the accent on the background 8.9, text on the accent 7.7.
- The app's touches in `styles.css` (`[data-theme="ember"]`): the warm meter face (its backlit card suits the valves),
  the waveform's played part past the pointer in a darker orange, the cover behind the Now Playing screen a little
  fainter, a faint ring around the seek thumb.
- Added to the theme list (`theme.js`), the page (`index.html`), every showcase page, and the demo's fake API. The
  server takes it from the themes folder.

## Changes
- `static/wax-design/themes/ember.css` (new), `static/wax-design/tokens.css`, `static/wax-design/theme.js`
- `static/index.html`, `static/styles.css`, `static/lab/*.html`
- `demo/fake-api.js`
- Tests: `tests/test_appearance.py` (Ember is a theme; every showcase page loads every theme), `tests/demo.test.js`,
  screenshot tests: the library, an album and Now Playing in Ember; the theme select lists it; the showcase shows three
  themes.

## Verification
- Python suite, node tests, ruff clean.
- Screenshot tests: new `ember-library.png`, `ember-album.png`, `ember-now-playing.png` (mobile and desktop), looked
  at; `lab-themes.png` and `lab-tokens-roles.png` gain the Ember panel and column. No other PNG changed.

## Files modified
- `static/wax-design/themes/ember.css`, `static/wax-design/tokens.css`, `static/wax-design/theme.js`
- `static/index.html`, `static/styles.css`, `static/lab/index.html`, `static/lab/components.html`, `static/lab/themes.html`,
  `static/lab/tokens.html`, `static/lab/volume.html`
- `demo/fake-api.js`
- `tests/test_appearance.py`, `tests/demo.test.js`, `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/*.png`
- `CHANGES/2026-12-14_feat-ember-theme.md`
