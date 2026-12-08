# feat: with Blue glow meters, the Now Playing screen in black glass and light blue

**Date:** 2026-12-08
**Type:** Feature

## Intent

The blue power meters sit best on black: with that look, the whole Now Playing screen turns darker, keeping some of the
cover's colours, with light blue controls.

### Prompts summary

1. "When the vu meter is theme dark blue glow could we do the player more black? but still with some color thieving."
   A plan was shown; then "also the button accent color could be a light blue" and "build it".

## Design

- The screen takes the meters' look (`look-blue` on `#np-full`, next to `theme-blue` on the meters), so the palette
  button and Settings switch both at once. Warm is unchanged.
- Background: near black (#050506); the blurred cover stays as a tint (24%, more saturated) fading to black lower down.
- Behind the big meters, a soft blue spill, as their backlight on the glass.
- Controls in light blue (#9cc8ff): the play button (dark navy icon), seek bar, volume, active icons, the album link,
  the device chip, the seek label; secondary text in cool greys instead of warm beige. Variables
  (`--npf-accent`, `--npf-soft`, `--npf-dim`) keep it in one place.

## Changes

- `static/styles.css`: the `.np-full.look-blue` rules.
- `static/js/nowplaying.js`: `_showTheme` sets the screen's look.
- README.

## Verification

- Screenshot tests `now-playing-blue.png` (cover) and `now-playing-blue-meters.png` (big meters), desktop and mobile;
  the suite twice in a row without retries.
- `ruff`, the unittest suite, demo tests, `node --check`.

## Files modified

- `static/styles.css`, `static/js/nowplaying.js`, `tests/screenshots/views.spec.js`, the new screenshots, `README.md`
