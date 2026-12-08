# feat: the waveform as the Now Playing screen's seek bar, above the volume

**Date:** 2026-12-08
**Type:** Feature

## Intent

The player bar had a waveform seek bar; the Now Playing screen still had a plain line. The owner wanted the waveform
there too, placed down with the volume.

### Prompts summary

1. "In the player can we have the wave form in place of the simple slider." The plan was approved ("Yes, build it");
   then "I feel the wave form would be better down, next to volume etc...".

## Design

- `waveform.js` draws one track's shape (loaded once) into several seek bars: the player bar and the Now Playing
  screen, each with its own position (the screen previews drags), hover and colours. The screen's colours follow its
  look: cream with Warm meters, light blue with Blue glow.
- On the screen the waveform replaces the line and thumb (56 px, 44 px on a narrow screen); seeking stays the same
  (click, drag, keys, the time on hover, the target held). Without a waveform the plain line stays.
- The seek bar and its times moved below the play buttons, just above the volume row.
- Fix from the previous change: in Blue glow the big play button's icon was light blue on light blue (a later rule for
  the round buttons won); it is dark navy again.

## Changes

- `static/js/waveform.js` (targets), `static/js/nowplaying.js` (position to the screen's waveform, redraw on a look
  change), `static/index.html` (the canvas; seek moved down), `static/styles.css`.
- Screenshot tests: the screen's seek bar is a drawn waveform; the screen tests wait for it before their shots.

## Verification

- Screenshots of the screen (cover, big meters, Album tab, Blue glow) updated on desktop and mobile; the whole suite
  three times in a row without retries.
- `ruff`, the unittest suite, `node --check`.

## Files modified

- `static/js/waveform.js`, `static/js/nowplaying.js`, `static/index.html`, `static/styles.css`, `README.md`
- `tests/screenshots/views.spec.js`, the Now Playing screenshots
