# fix: Blue glow: every colour blue (text, icons, buttons, sliders, drawer, volume overlay)

**Date:** 2026-12-08
**Type:** Fix

## Intent

"Every color needs to use blue accent, all buttons, sliders and text": the title, the round buttons' icons, the heart,
the volume, and what opens over the screen (queue drawer, volume overlay) still used the warm palette.

### Prompts summary

1. "Sorry but every color need to use blue accent, all buttons sliders and text."

## Design

- Variables on the screen and on the body while it is open in that look (`np-look-blue`): accent #9cc8ff, text #dce9ff,
  soft #a9c3e8, dim #6f87a9.
- The title and values in pale blue, the round buttons' icons and the liked heart in the accent, icons in soft blue;
  the volume overlay and the queue drawer (tabs, text, accents, buttons, history marks) in the same blues on black.

## Verification

- Screenshot tests `now-playing-blue.png`, `now-playing-blue-meters.png` updated (desktop, mobile); the suite passes.

## Files modified

- `static/styles.css`, `static/js/nowplaying.js`, the blue screenshots
