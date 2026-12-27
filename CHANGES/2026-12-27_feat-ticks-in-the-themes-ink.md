# Ticks in the theme's ink

## Intent
**Prompts summary:** a tick is white in every theme, and hard to see on a light colour: show it before and after, with the contrast in numbers, for the owner to decide.

## Design
- The tick is drawn in the theme's own ink (`--wx-on-primary`), as the words on its buttons are. Contrast on its box, white and then ink: Blue glow 1.7 and 10.3, Silver hifi 9.5 and 8.9, Black hifi 1.4 and 12.3,
  Graphite 1.2 and 16.1, Pixel 1.0 and 21.0. A sign should have 3 or more.
- The three ticks of Settings > Backup had the browser's blue, and get the theme's colour as all others.

## Changes
- `static/styles.css`, `static/js/backup.js`

## Verification
- A page test in every theme.

## Files modified
- the files above, `tests/screenshots/views.spec.js`
