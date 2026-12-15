# feat: Blue glow in Saira

## Intent
The first theme with fonts of its own: Blue glow uses Saira (Google Fonts) for all its text.

Prompts summary:
- "can you use this font for one of the theme?" with a link to Saira on Google Fonts; then the owner chose Blue glow,
  and Saira everywhere (titles, labels and body).

## Design
Saira is a squared sans, close to the lettering on an amplifier's front panel, which fits Blue glow's black glass and
light blue. The theme file sets the three font roles to Saira (system-ui as the fallback) and `--wx-font-source` to
Saira's regular, 500, 600, 700, 800 and italic 400 and 700, the weights the app uses. `theme.js` asks Google Fonts for
them only when Blue glow is shown, as built in the typography PR; Warm and Ember keep Noto Serif and Manrope. Nothing
else changes: the layout (the Now Playing screen measures its text) and the showcase's font table follow by themselves.

## Changes
- `static/wax-design/themes/blue-glow.css`: the font roles and their source.
- `tests/screenshots/views.spec.js`: the Blue glow test checks that Saira is asked for, loaded and used.
- `tests/screenshots/{desktop,mobile}/`: the Blue glow pictures (library, album, settings, Now Playing, meters) and
  the showcase's themes and tokens pictures.

## Verification
- Screenshot Tests in Docker: full suite green (one known flaky toast test passed on retry); the new pictures looked at.
- `python -m unittest tests.test_appearance tests.test_design_tokens`: a theme may set fonts, every token is defined.

## Files modified
- `static/wax-design/themes/blue-glow.css`
- `tests/screenshots/views.spec.js`
- `tests/screenshots/desktop/*.png`, `tests/screenshots/mobile/*.png` (the Blue glow and showcase pictures)
- `CHANGES/2026-12-15_feat-blue-glow-saira.md`
