# Draggable seek and volume thumbs

## Intent
The owner asked to drag the player slider with the mouse, with a thumb on it.
Prompt summary: "I'd like to drag the slider with mouse, with a thumb on the slider".

## Design
- The seek line on top of the now-playing bar gets a round thumb at the current position.
  Pointer events with pointer capture, so the drag keeps working when the pointer leaves the bar (mouse and touch).
- While dragging, the thumb and the time follow the pointer, polling does not move them, and the seek is sent once,
  on release. A cancelled pointer sends nothing.
- The hit area is taller than the 4px line, and the thumb grows on hover and while dragging.
- Keyboard: the bar is a focusable `role="slider"`; arrow keys seek 10 s, Page Up/Down 60 s.
- The volume range gets the same thumb and a filled track, instead of the browser default look.

## Changes
- `static/index.html`: seek bar markup (line, fill, thumb, slider ARIA attributes).
- `static/js/player.js`: `initSeekBar()` (drag, keyboard), `_showPosition()`, volume fill.
- `static/js/init.js`: calls `initSeekBar()`.
- `static/styles.css`: seek bar and volume thumb styles.

## Verification
- Checked on the local server: the thumb shows, a drag previews the position and time, a cancelled drag sends no seek.
- New screenshot test "drag the seek thumb": drags with the mouse and checks a single seek at the right position.
- Screenshot baselines regenerated (the thumbs show in every view with the bar).

## Files modified
- `static/index.html`, `static/js/player.js`, `static/js/init.js`, `static/styles.css`
- `tests/screenshots/views.spec.js`, `tests/screenshots/{mobile,desktop}/*.png`
- `CHANGES/2026-12-04_feat-slider-thumbs.md`
