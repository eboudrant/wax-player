# Mouse wheel on the volume, level shown in the middle of the screen

## Intent
The owner asked: "when I hover the volume controls I'd like to use the mouse wheel to go down / up", to see the
volume level in the center of the screen while adjusting it when the device supports volume control, and
"no volume control, no slider".

## Design
- The wheel works anywhere over the volume control (icon and slider). Scrolling up makes it louder. A mouse notch
  moves it by 2 steps out of 100. Trackpad scrolls add up to the same steps. The page does not scroll while the
  pointer is there.
- Each change, from the wheel or the slider, shows a panel in the middle of the screen: a speaker icon (muted, low,
  high), the level and a bar. It fades out 1.2 s after the last change. It never takes clicks.
- The command still goes out 200 ms after the last change. For 2 s after a local change, the polled level from the
  renderer no longer moves the slider back while the new level is on its way.
- The slider was already hidden when the renderer has no RenderingControl. The wheel handler and the panel also check
  `can_volume`, so neither shows without volume control.

## Changes
- `static/js/player.js`: `setVolume` clamps, updates the slider and shows the panel; `showVolumeOsd`, `initVolumeWheel`;
  polls do not override a fresh local change.
- `static/js/init.js`: wires the wheel.
- `static/index.html`: the `#volume-osd` panel, a tooltip on the volume control.
- `static/styles.css`: panel styles, above modals and the player bar.

## Verification
- Screenshot tests: two wheel notches up from 32 give 36 (slider, panel and the command sent), one down gives 34, the
  panel hides by itself (new baseline `volume-osd.png`); with `can_volume: false` the volume control is hidden.
- Checked on the local server with the Evo selected: the page loads with no errors, the panel and the wheel handler are in place (the real
  volume was not changed).

## Files modified
- `static/js/player.js`, `static/js/init.js`, `static/index.html`, `static/styles.css`
- `tests/screenshots/views.spec.js`, `tests/screenshots/desktop/volume-osd.png`
- `CHANGES/2026-12-04_feat-volume-wheel.md`
