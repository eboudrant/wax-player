# feat: a site to show the design system (the lab, also on GitHub Pages)

## Intent
The component lab grows into the showcase of wax-design: its tokens, its themes and its components, in one place, on
the app and online.

Prompts summary:
- Earlier: the lab should become the design-system showcase. Then: "lastly can we have a site to show case the design
  system?"

## Design
- `static/lab/` keeps its job (the app's own code on pretend data, nothing sent to a device) and gets a header on every
  page: wax-design and its version, the pages, and a theme to show them in. The lab's theme is its own
  (`wax-design-lab-theme` in localStorage): choosing one there leaves the app's alone.
- Pages: **Overview** (how the system is built), **Tokens** (the roles of every theme side by side with their hex,
  the contrast of text on its background per theme, the palette, type, radii, elevation: all read from the stylesheets,
  so a new token or theme shows up by itself), **Themes** (the same app pieces in every theme, side by side: the page to
  design a theme on), **Components** (buttons, chips, album cards, track row, heart, navigation, toasts, dialog,
  sliders: states, classes, tokens), **Volume swipe** (the existing bench, now on the tokens).
  Album cards, the heart and the toasts come from the app's own functions (`albumCardHtml`, `wallCardHtml`,
  `heartButton`, `toast`); covers are drawn in the page.
- `tokens.css`: the Warm roles also apply under `[data-theme="warm"]`, so a Warm panel shows right inside a page in
  another theme (no change in the app).
- Only relative paths, so the lab runs as it is on GitHub Pages: `demo/build.py` adds `design/`, a short address
  (`https://eboudrant.github.io/wax-player/design/`) that leads to it; the README links it.

## Changes
- `static/lab/lab.css`, `lab.js` (new): the chrome, the lab's theme, pretend albums.
- `static/lab/index.html` (rewritten), `tokens.html`, `themes.html`, `components.html` (new), `volume.html` (tokens,
  relative paths, the header).
- `static/wax-design/tokens.css`: Warm roles under `[data-theme="warm"]` too.
- `demo/build.py`: `design/index.html`. `README.md`: the link. `CLAUDE.md`: wax-design and the showcase.
- Tests: `tests/test_demo_build.py` (the showcase is in the site, every local path is relative and exists);
  screenshot tests: `lab-themes.png`, `lab-tokens-roles.png` (mobile and desktop), the lab's theme does not touch the app's.

## Verification
- Looked at every page in the browser in Warm and Blue glow, no console error.
- Screenshot tests: the app's PNGs unchanged; the four new ones looked at.
- Python suite, node tests, ruff clean.

## Files modified
- `static/lab/lab.css`, `static/lab/lab.js`, `static/lab/index.html`, `static/lab/tokens.html`, `static/lab/themes.html`,
  `static/lab/components.html`, `static/lab/volume.html`
- `static/wax-design/tokens.css`
- `demo/build.py`, `README.md`, `CLAUDE.md`
- `tests/test_demo_build.py`, `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/lab-*.png`
- `CHANGES/2026-12-14_feat-design-showcase.md`
