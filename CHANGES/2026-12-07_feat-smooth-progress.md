# feat: smooth progress bar

**Date:** 2026-12-07
**Type:** Feature

## Intent

The progress bar moved once a second, when a new position came from the server. It should move smoothly, to the
pixel.

### Prompts summary

1. Asked for a smooth progress bar at 1 pixel precision while playing.
2. Asked for an optimistic update, corrected as data comes from the device.

## Design

- **Optimistic**: the page knows where the track was at the last update and moves the bar on its own, on every
  animation frame, redrawing only when it moves by a device pixel (about 5 redraws a second for a 6 minute track on a
  wide screen). The time label follows.
- **Corrected by the device**: each update is compared with the expected position. Under 2 s apart, a quarter of the
  difference is taken and the bar never goes back; more (a seek, another track, the device's own controls), the
  device's position is taken as it is.
- **Commands act at once**: a seek puts the bar where it was dropped and holds it there for 2.5 s against updates sent
  before the seek; Play and Pause start or stop the bar on the click.
- **Playing in this browser**: the page's own clock is used directly.
- **Waveform**: the played color ends at the exact pixel, inside a bar if need be (the bars are drawn twice, the
  played colors clipped); bar heights are cached per track and width, as the canvas is now redrawn often.
- The CSS transitions on the plain seek line (0.9 s linear) are gone: the frames move it now.
- `Date.now()` for the clock: the screenshot tests fix it, so their bars do not move.

## Changes

- `static/js/player.js`: `_anchorTo`, `_expected`, `_optimistic`, `_tick`; `_showPosition` sets the time label.
- `static/js/waveform.js`: clipped played part, cached bars. `static/styles.css`: transitions.
- Screenshot tests updated (the played edge of the waveform).

## Verification

- Demo build in Chrome, pane visible: 61 frames a second, 16 redraws in 3 s, each a 1 device pixel step, never
  backwards; a seek jumps and holds (no pull back from an older update); pause stops the bar at once, resume goes on.
- Screenshot tests regenerated and compared: the waveform's played edge is the change.

## Files modified

- `static/js/player.js`, `static/js/waveform.js`, `static/styles.css`
- `tests/screenshots/desktop/*.png` (24)
- `CHANGES/2026-12-07_feat-smooth-progress.md`
