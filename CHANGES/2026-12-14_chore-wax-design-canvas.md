# chore: the waveform and the meter faces read their colours from wax-design

## Intent
Third step of the wax-design design system (`docs/design-system.md`): the canvas drawings had their own colours in
JS, out of reach of a theme.

Prompts summary:
- "refactor all the ui code ... to extract a design system", then "as a spike let's add wax-design to wax-player ...
  blue glow will be the first theme, theme is global".

## Design
- `static/wax-design/theme.js` (new, shared): `WaxDesign.token(el, name)` reads a `--wx-` token on an element,
  `WaxDesign.color(channels, alpha)` makes the `rgba()` a canvas takes from a token's RGB channels.
- Waveform: component tokens `--wx-wave-played`, `-ahead`, `-hover`, `-hover-alpha`, `-rest`, `-rest-alpha` in
  `styles.css`. Each seek bar reads them on its own canvas, so it takes the colours of where it is: the Blue glow values
  sit on `.np-full.look-blue` (in the legacy block) for now. `isBlue()` and the two colour objects are gone.
- Meter faces: their materials (the backlight, the ink, the lamp, the blue glass) are drawn objects, not theme colours:
  they move to one `FACES` object between `wax-design: meter face materials` markers. What the warm face shares with
  the app (its card, the bottom band and its line, the channel letter, the type) reads the roles, once when the
  screen shows its theme.
- Component tokens of the app are now declared on `:root, [data-theme]`, so a theme applied to a part of the page
  (the lab will show themes side by side) re-derives them from its own roles.
- The raw-colour test no longer skips any JS file.

## Changes
- `static/wax-design/theme.js` (new), `static/wax-design/tokens.css` (`--wx-sand-500`).
- `static/index.html`: loads `theme.js`.
- `static/styles.css`: waveform tokens; component tokens on `:root, [data-theme]`.
- `static/js/waveform.js`, `static/js/nowplaying.js`: colours from the tokens.
- `tests/test_design_tokens.py`: no pending files.

## Verification
- Screenshot tests (Docker, `maxDiffPixels: 0` by default, the meters with their own tolerance): no new or changed PNG.
- `node --check`, Python suite, ruff clean.

## Files modified
- `static/wax-design/theme.js`, `static/wax-design/tokens.css`, `static/index.html`, `static/styles.css`
- `static/js/waveform.js`, `static/js/nowplaying.js`
- `tests/test_design_tokens.py`
- `CHANGES/2026-12-14_chore-wax-design-canvas.md`
