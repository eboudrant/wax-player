# fix: the volume slider with a finger: a swipe by direction and speed, a tap nudges

## Intent
On the iPad the volume slider was clumsy, hard to pick up: its handle was 14 px, Safari moves a slider only from its
handle, and a slanted swipe scrolled the page.

Prompts summary:
- "the swipe to change volume is clumsy, hard to pick the swipe"; "on both player and mini player"
- "I feel it should just use the swipe direction and velocity"
- "I feel a tap should do something too"

## Design
- `attachTouchVolume` (player.js) on the player bar's slider and the Now Playing screen's: a finger's swipe along the
  slider, not the place it lands. Right is louder, left quieter; the change follows the distance at the slider's own
  scale times a gain from the swipe's speed: 0.4 at a crawl (fine steps), up to 2.5 for a flick (1x at 0.6 px/ms,
  smoothed so one jerky event does not leap). The swipe goes on off the bar (the pointer is captured).
- A tap (a finger that moved less than 6 px) nudges the volume 2 steps towards its side of the handle: not a jump to
  where it landed, so a tap near the end cannot blast the speakers.
- While the finger is on it, no update from the device moves the slider back; the volume is sent as before (the last
  value after a 200 ms pause), within the device's limit.
- The browser's own slider is kept for the mouse; for a finger its touch handling is held (it would jump under the
  finger) and the page does not scroll from it (`touch-action: none`).
- On a touch screen (`pointer: coarse`) every slider of this style (also in Settings) has a 44 px zone and a 24 px handle;
  it looks the same otherwise.

## Changes
- `static/js/player.js`: `attachTouchVolume`, `_volumeHeld` (the player bar's update waits for the finger).
- `static/js/nowplaying.js`, `static/js/init.js`: the two sliders get it; the Now Playing update waits for the finger.
- `static/styles.css`: the touch zone and handle.
- `tests/screenshots/views.spec.js`: the touch test; the sideways phone and the Settings devices screenshots (handles).

## Verification
- Screenshot test on the touch project at an iPad's size, with real touch events, for both sliders: a tap right of the
  handle is 2 louder (no jump to the end), left of it 2 quieter; a slow swipe right is louder, left quieter; a fast swipe
  goes further than a slow one; a device update while the finger is down does not move it; a long fast swipe stops at
  the device's limit; the volume is sent. Run 3 times in a row: stable.
- The whole suite passes (174); the mouse's slider and wheel test unchanged.
- Not tried on a real iPad from here.

## Files modified
- `static/js/player.js`, `static/js/nowplaying.js`, `static/js/init.js`, `static/styles.css`
- `tests/screenshots/views.spec.js`, `tests/screenshots/mobile/{now-playing-sideways,settings-devices}.png`
- `CHANGES/2026-12-09_fix-volume-touch.md`
