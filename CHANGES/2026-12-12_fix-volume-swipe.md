# fix: the volume swipe in any direction, on the whole volume row, sent while it moves; a volume lab to try it

## Intent
The volume swipe on the iPad did not work well: it should listen to right and left, up and down, and be continuous.
And a small page to validate and test it.

Prompts summary:
- "fix the volume, the swipe to control volume should also be continuous and listen up down / right left, it didn't
  work well"
- "build a small ui so I can validate / test the new volume widget"
- "tap should set volume where it was tapped" (it nudged by 2 steps); "I think the swipe is a little too sensitive"
- "keep the test site somewhere, we're building the components from a design system": `static/lab/`, an index and
  one page per component, the volume one first

## Design
- The swipe zone is the whole volume row (the player bar's slider and its icon; on the Now Playing screen the slider,
  the - and + buttons and the level), not only the thin slider: easier to hit, and on a phone, where the row has no
  slider, a swipe there works too.
- Any direction: right or up is louder, left or down quieter (the distance along the swipe: x minus y), by its speed as
  before, now gentler (0.25 to 1.5 times the slider's own scale, 1x at 0.8 px/ms; it was 0.4 to 2.5 at 0.6: "a little too
  sensitive"). A tap on the slider sets the volume where it was tapped (the
  slider ends at the device's limit set in Settings); a tap on - or + is theirs.
- Continuous: `setVolume` sent the level only once nothing had moved for 200 ms, so during a swipe the speakers did not
  follow. Now it is sent at most every 150 ms while it moves, the last value always (also for the mouse wheel and the
  slider). Timed with `performance.now()`: the screenshot tests freeze `Date.now()`, which hid that.
- `static/lab/volume.html`: the app's own player.js on a pretend device, nothing sent to a server or a device. Both rows
  (the player bar's, the Now Playing screen's), the level, the swipe's direction, speed and gain, held or not, the
  commands that would go out with their times, and sliders to tune `TOUCH_VOLUME` live.

## Changes
- `static/js/player.js`: `attachTouchVolume(input, zone)` (any direction, the whole zone), `setVolume` sends every 150 ms.
- `static/js/init.js`, `static/js/nowplaying.js`: the zones (`#np-volume-wrap`, `#npf-volume`).
- `static/styles.css`: `touch-action: none` on the zones.
- `static/lab/index.html`, `static/lab/volume.html` (new): the component lab. `server/handler.py`: a static folder
  (`/static/lab/`) gives its index page. `CLAUDE.md`: the lab in the code map.
- `tests/screenshots/views.spec.js`: the touch test (up, down, from the icon, sent while held), the lab test.

## Verification
- Screenshot tests with real touch events at an iPad's size, both rows: a tap sets the volume where it was tapped (80%: 40, half: 25 with a limit of 50); a slow swipe right is
  louder; volume commands go out while the finger moves (2 or more during one swipe); a swipe up is louder, down quieter;
  from the speaker icon beside the slider too; left quieter; a fast swipe goes further than a slow one; held against
  device updates; the device limit. The lab: a swipe up on the row (a phone: no slider there) raises the level, the
  commands are listed, no request reaches the server. 11 volume tests, three runs in a row: stable.
- The whole suite passes.

## Files modified
- `static/js/player.js`, `static/js/init.js`, `static/js/nowplaying.js`, `static/styles.css`, `static/lab/volume.html`
- `server/handler.py`, `tests/test_library.py`, `CLAUDE.md`
- `tests/screenshots/views.spec.js`, `CHANGES/2026-12-12_fix-volume-swipe.md`
