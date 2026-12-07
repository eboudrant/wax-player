# fix: review before 0.4.0: meters reference, calibration edge cases

**Date:** 2026-12-07
**Type:** Fix

## Intent

A careful review of everything since 0.3.0 (device zones, Now Playing screen, amp-like meters, timing calibration)
before releasing 0.4.0, and the fixes for what it found. The plugin version goes to 0.4.0 for the release.

### Prompts summary

1. "ok release it": review first (the owner's rule before shipping a version), then the release.

## Design and changes

- **Meters reference** (`server/player.py`): the automatic reference is taken from the first listening volume, not
  from a muted page or the lowest step (-120 dB), from which any volume would pin the needles.
- **Calibration dialog** (`static/js/calibrate.js`): a run that is gone (a server restart) is said, instead of a
  frozen dialog; when the device plays another source (radio, Spotify), the dialog says it stops and does not come back
  by itself, instead of promising it comes back.
- **Calibration server** (`server/calibrate.py`): the listen of the track playing goes on afterwards (what was heard
  still counts towards one play, not a second one); Stop waits until the music is back (up to 15 s, longer than a slow
  request to the device); one run per device even with two quick Starts (checked and registered at once); a tap's
  time must be a real time, now.
- **Privacy** (`server/handler.py`): a browser's meter settings can only be changed from that browser.
- `.claude-plugin/plugin.json`: 0.4.0.

## Verification

- New tests: the listen goes on and counts once, taps that are not now are refused and Stop waits for the music, the
  reference is not taken at -120 dB but at the first listening volume. 174 unit tests pass, ruff, bandit, 15 demo
  tests, screenshot tests.

## Files modified

- `server/player.py`, `server/calibrate.py`, `server/handler.py`, `static/js/calibrate.js`, `.claude-plugin/plugin.json`
- `tests/test_calibration.py`, `tests/test_meters_sync.py`, `CHANGES/2026-12-07_fix-release-review.md`
