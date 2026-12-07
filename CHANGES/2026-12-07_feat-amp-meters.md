# feat: VU meters that move like an amp's: in step with the sound, with the volume, in stereo

**Date:** 2026-12-07
**Type:** Feature

## Intent

The meters of the Now Playing screen should move like the ones on an amp, with the audio being played: in step with
what you hear, up and down with the volume, at a real VU meter's speed, as a stereo pair. The volume must also be
controllable with the mouse on that screen.

### Prompts summary

1. Asked whether the VU meter is realistic and true to the audio; the answer listed what is exact (levels from the
   file, the VU scale) and what is not (needle overshoot, calibration, timing on the Evo).
2. "I want this vu meter to move like the one I have on an amp, according to the current audio"; "need to work
   stereo". A plan was shown and approved.
3. "Also I need to be able to control the volume using mouse on this ui mode".

## Design

- **The precise position** (`server/player.py` `PositionClock`): the Evo reports its position in whole seconds and the
  server read it once a second, so the needles could trail the sound by up to a second. Each reading bounds the moment
  the track started (`at - pos - 1 < start <= at - pos`, widened by half the request's duration). The next reading is
  timed for the moment the count should tick over if the track started in the middle of that window (`next_tick`):
  whichever second it reports, half the window goes, a binary search on the clock. Simulated with requests of 10 to
  40 ms: after 7 readings the error is under 15 ms (95% of runs) with 10 ms requests, under 30 ms with 40 ms ones. A
  reading outside the window (seek, pause, another track) starts again; the window widens by 2 ms a second for clocks
  that drift. Polling stays about once a second (0.3 to 1.6 s while narrowing, 0.9 to 1.1 s after).
- **On the page's time**: the state carries `clock` (the precise position at server time `at`) and `server_time`; the
  page keeps the offset between its clock and the server's from the poll with the shortest round trip of the last 20
  (`serverOffset`, player.js). A device that keeps sound before playing it is matched by **Timing** in Settings, per
  device, set by ear (-1000 to +1000 ms); nobody touched the Evo for this.
- **With the volume, like an amp** (`streammagic.zone`): the Evo's volume in dB (`volume_db`, read in the request that
  already checked standby, never set). A browser's is its gain (20 log10 of its level). The needles add `volume_db -
  ref_db`; the reference is the first volume seen, per device, and **Use the current volume** sets it again. **Follow
  the volume** can be turned off. Devices that do not say: the recording's level, as before.
- **VU speed**: the needle spring now reaches 99% of a level in 300 ms with a 1.1% overshoot (was 321 ms and 2.8%), as
  the VU standard asks (IEC 60268-17: 300 ms +/- 10%, overshoot 1 to 1.5%); simulated step response.
- **Stereo**: L and R side by side everywhere, as on an amp. On a wide screen, big meters span the top with the
  controls below (two columns when the screen is under 760 px tall, and on a phone on its side).
- **Volume with the mouse**: the wheel anywhere on the screen (the bar's wheel code, now reusable), a slider beside the
  minus and plus buttons (sized to the row, hidden on a phone), the level and its dB under the number. Within the
  device's limit.

## Changes

- `server/player.py`: `PositionClock`, timed polls (`_next_poll`), `volume_db`, `volume_db_of`; state `clock`,
  `server_time`, `volume_db`, `meters`.
- `server/streammagic.py`: `zone()` (standby and volume in dB in one request).
- `server/renderers.py`: `meter_settings`, `set_meter_settings` (in `data/settings.json`), in the device list.
- `server/handler.py`: `POST /api/renderers/meters`.
- `static/js/nowplaying.js`: the sound's position, volume gain, VU constants, volume slider and wheel.
- `static/js/player.js`: `serverOffset`, reusable `initVolumeWheel`, the screen's volume follows `setVolume`.
- `static/js/settings.js`, `static/index.html`: VU meters per device (timing, follow the volume, reference).
- `static/styles.css`: stereo layouts, the volume slider and its row.
- `demo/fake-api.js`, `demo/fake-data.js`: the same fields and setting (the demo is its own clock).
- README (features, Now Playing, settings), CLAUDE.md code map.

## Verification

- `tests/test_meters_sync.py`: the clock narrows to a few hundredths with timed readings (50 random runs), a single
  reading, exact positions, seek and next track, drifting clocks over ten minutes; meter settings (defaults, per
  device, limits). 163 unit tests pass, ruff, bandit.
- `tests/demo.test.js`: precise position, volume in dB, the reference, the settings route (15 tests pass).
- Screenshot tests: the screens with stereo meters, Settings with the VU meter rows, and a new test: the wheel sends
  one step of 2, the slider stops at the device's limit (desktop) or is hidden (phone). 93 pass.
- Demo site: no element outside the screen at 1920x1080, 1440x900 (also with the drawer), 1280x720, 1024x768,
  768x1024, 375x812, 812x375, cover and big meters; the wheel moves the demo device's volume and the needles' gain.
- Read only, on the Evo: `zone/state` gives `volume_db` (-60 at 10%) and whole-second positions. Nothing was played or
  changed on it. Not checked: the delay inside the Evo (the Timing setting is for that).

## Files modified

- `server/player.py`, `server/streammagic.py`, `server/renderers.py`, `server/handler.py`
- `static/js/nowplaying.js`, `static/js/player.js`, `static/js/settings.js`, `static/index.html`, `static/styles.css`
- `demo/fake-api.js`, `demo/fake-data.js`
- `tests/test_meters_sync.py` (new), `tests/demo.test.js`, `tests/screenshots/views.spec.js`,
  `tests/screenshots/{desktop,mobile}/*.png`
- `README.md`, `CLAUDE.md`, `CHANGES/2026-12-07_feat-amp-meters.md`
