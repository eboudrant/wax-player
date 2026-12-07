# feat: calibrate the VU meter timing: a click plays, you tap along

**Date:** 2026-12-07
**Type:** Feature

## Intent

A device keeps some sound before its speakers play it, so the VU meters need a timing per device. Setting it by ear
with a slider is hard; this measures it: a click plays on the device and the listener taps along.

### Prompts summary

1. "Can you build some UI to help setup the delay? ie play a sound, I click when I hear it."
2. The plan proposed tapping along with a steady beat instead of reacting to one sound (reaction time would add about
   200 ms); approved.

## Design

- **Click track** (`server/calibrate.py`, stdlib `wave`): 4 s of quiet, then 16 clicks one second apart (every fourth
  higher), a sharp onset right on each second. Made once in `data/calibration/`, served at `/calibration/clicks.wav`
  like the music (Range, DLNA headers, HEAD). Never in the library or the history.
- **The run**: the zone's player stops polling (`Player.calibrating`: the click is not "another source", the queue does
  not move on, nothing is recorded), what plays is noted, the clicks play, and the run times the device with its own
  `PositionClock` (timed readings, as the player does; a browser's own reports for "This browser"). It ends at the end
  of the clicks, on Stop, or when the dialog closes; then the music comes back: playing from where it was, paused there,
  or nothing.
- **Taps**: the page sends each tap with the event's own time (`performance.timeOrigin + timeStamp`) on the server's
  clock (`serverOffset`). Each tap minus the moment the device's count passed its click is one delay (a tap goes with
  the click 300 ms after it or 700 ms before it); the first 4 taps, finding the rhythm, are left out. The result is the
  median; it is trusted with 6 taps or more and a median absolute deviation under 60 ms. **Save as timing** stores it.
- **Dialog** (`static/js/calibrate.js`): what will happen (the music stops and comes back, the volume is not changed),
  a big Tap button (Space and Enter too) with a dot per click and a running estimate, then the result with Try again and
  Save. Opened from **Calibrate…** next to Timing in Settings > Devices; it works on the device chosen there.
- **Demo**: no sound there, so the calibration says it needs a real device.

## Changes

- `server/calibrate.py` (new), `server/player.py` (`calibrating`), `server/browser.py` (`reported_at`),
  `server/handler.py` (`/calibration/clicks.wav`, `/api/calibration...`, `_send_audio` shared with `/media/`).
- `static/js/calibrate.js` (new), `static/js/settings.js`, `static/js/init.js`, `static/index.html`, `static/styles.css`.
- `demo/fake-api.js`. README, CLAUDE.md.

## Verification

- `tests/test_calibration.py`: the click file (format, length, first click on the exact sample), delays from taps
  with jitter (180 ms found within 20 ms), irregular or too few taps not trusted, a stray tap, and full runs on a
  simulated device: delay measured, music given back playing (same track), paused (loaded, not playing), or nothing.
  171 unit tests pass, ruff, bandit; 15 demo tests.
- Screenshot test: Settings > Calibrate, the three steps of the dialog, taps by pointer and keyboard sent with the
  server's time, Save sent for the device chosen in Settings. 95 pass.
- End to end on a test server with no network device and the page's audio muted ("This browser"): taps placed 120 ms
  after each click measured 116 ms; a run left alone ended by itself and gave the device back.
- Not run on the Evo (left to the owner).

## Files modified

- `server/calibrate.py`, `server/player.py`, `server/browser.py`, `server/handler.py`
- `static/js/calibrate.js`, `static/js/settings.js`, `static/js/init.js`, `static/index.html`, `static/styles.css`
- `demo/fake-api.js`
- `tests/test_calibration.py`, `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/*.png`
- `README.md`, `CLAUDE.md`, `CHANGES/2026-12-07_feat-meter-calibration.md`
