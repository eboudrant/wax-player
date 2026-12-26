# The playing track has a filled row

## Intent
On an album's page one sees at once which track plays.
**Prompts summary:** the playing track is hard to find in some themes; the owner said yes to a quiet filled row.

## Design
- In Black hifi, Graphite and Pixel the theme's first colour is nearly the text's, so a title in that colour did not stand out. The row is now filled (`surface-high`, the theme's
  corners) and a speaker stands in place of the track's number. The title keeps its colour.
- The lines above and under the filled row go. Nothing else moves; under the mouse the speaker is the play button, as the number is; not under a finger, whose hover stays on
  the row that was tapped.
- The same in the Album tab beside a page. Up next already had its own filled row, and keeps it.
- A screen reader hears "Playing" there, and that it is the current one (`aria-current`).

## Changes
- `static/styles.css`, `static/js/album.js`, `static/js/player.js`, `static/index.html` (the class that comes later), the components page.

## Verification
- `views.spec.js`: the row in the five themes, desktop and phone, and what the mouse does. The pictures that show a playing track, made again and looked at.

## Files modified
- `static/`, `tests/screenshots/`
