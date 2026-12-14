# feat: themes for the whole app; Blue glow is the first

## Intent
Blue glow was a look of the meters, chosen per device, and it recoloured only the Now Playing screen through about 70
override rules. The owner wants themes for the whole app, one place to change them, Blue glow first.

Prompts summary:
- "once design system is extracted I want to work on some new themes, not just the full player like blue glow but all
  the app", then "blue glow will be the first theme, theme is global".

## Design
- A theme is a wax-design file, `static/wax-design/themes/<id>.css`, that sets only the roles under
  `[data-theme="<id>"]`. `themes/blue-glow.css`: black glass surfaces, light blue text and accents, from new palette
  entries (night, sky, glass, electric) in `tokens.css`. Warm stays the default, on `:root`.
- `static/wax-design/theme.js` lists the themes, puts the one this browser saw last on `<html>` before the first paint
  (localStorage), and `WaxDesign.apply(id)` switches: the `theme-color` meta follows the background, and a
  `wx-themechange` event lets canvas code redraw (waveform, meters).
- The server keeps one theme for the app (`server/appearance.py`, in `settings.json`), given in `/api/status` and set
  with `POST /api/settings/theme`; every page applies it at its next status. Settings > Appearance chooses it.
- The meters' face follows the theme: `--wx-meter-face` (warm or blue) in `styles.css`. The per-device "Look" select is
  gone; the rated power (the blue meters' watts) stays per device and shows when the face is blue.
  Carried over: a device saved with the blue look gives Blue glow to the whole app, once, if no theme was chosen.
- The app's own touches per theme are component tokens in `styles.css` (`[data-theme="blue-glow"]`: the transport icons
  and album link in the accent, the cover behind the screen fainter, a ring on the seek thumb, the waveform's colours).
  The blue face's glass panel and its glow on the stage are rules of the face (`.face-blue`), not of the theme.
  The ~70 legacy override rules are deleted.
- The drawer, the volume overlay and every other view simply follow the roles: Blue glow now reaches all of them.

## Changes
- `static/wax-design/themes/blue-glow.css` (new), `tokens.css` (palette), `theme.js` (themes, apply).
- `static/index.html`: the theme file; Settings > Appearance.
- `static/styles.css`: legacy Blue glow block replaced by component tokens, the blue-glow block and the face rules.
- `static/js/nowplaying.js` (`_face()` from the token, `face-*` classes), `settings.js` (theme select, no meter look),
  `init.js` (applies the status's theme), `waveform.js` (redraws on a theme change).
- `server/appearance.py` (new), `server/handler.py` (status field, endpoint), `server/renderers.py` (no meter theme).
- `demo/fake-api.js`: the theme in the status and its endpoint, no meter theme.
- Tests: `tests/test_appearance.py` (new: choice, bad names, the carried-over blue look, the theme lists agree, a theme
  sets roles only), `test_meters_sync.py`, `demo.test.js`, `test_design_tokens.py` (no legacy block left);
  screenshot tests: the theme switch in Settings, the library, an album and Settings in Blue glow; the Blue glow meters
  test sets the app's theme.

## Verification
- Python 287 tests, node tests, ruff, bandit clean.
- Screenshot tests: the Now Playing Blue glow screenshots still match (within their usual tolerance for the moving
  needles). Changed on purpose: `settings.png` and `settings-devices.png` (Appearance section; no meter look).
  New: `blue-glow-library.png`, `blue-glow-album.png`, `blue-glow-settings.png` (mobile and desktop), looked at.

## Files modified
- `static/wax-design/themes/blue-glow.css`, `static/wax-design/tokens.css`, `static/wax-design/theme.js`
- `static/index.html`, `static/styles.css`, `static/js/nowplaying.js`, `static/js/settings.js`, `static/js/init.js`, `static/js/waveform.js`
- `server/appearance.py`, `server/handler.py`, `server/renderers.py`
- `demo/fake-api.js`
- `tests/test_appearance.py`, `tests/test_meters_sync.py`, `tests/test_design_tokens.py`, `tests/demo.test.js`,
  `tests/screenshots/views.spec.js`, `tests/screenshots/fixtures.js`, `tests/screenshots/{desktop,mobile}/*.png`
- `CHANGES/2026-12-14_feat-blue-glow-theme.md`
