# Mini player uses the full width of the window

## Intent
The owner: "use all the width you can on the mini player, the waveform stretch".

## Design
- The bar's row was capped at the page width (`max-w-7xl`, 1280 px) and centered, so on a wider window the waveform
  stopped short of the edges. The row now spans the window; cover, title, controls and volume keep their size and the
  waveform takes everything left (it already redraws on resize).

## Changes
- `static/index.html`: no max width on the bar's row.
- `tests/screenshots/views.spec.js`: a 1920 px window test (waveform width and a screenshot of the bar).

## Verification
- Screenshot tests: the new wide-window baseline shows the waveform from the title to the controls; the 1280 px and
  phone baselines are unchanged.

## Files modified
- `static/index.html`, `tests/screenshots/views.spec.js`, `tests/screenshots/desktop/waveform-wide.png`,
  `CHANGES/2026-12-04_feat-full-width-player.md`
