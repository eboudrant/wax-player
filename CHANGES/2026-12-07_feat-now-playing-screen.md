# feat: Now Playing screen with VU meters, and an Album tab in the drawer

**Date:** 2026-12-07
**Type:** Feature

## Intent

A screen for listening rather than browsing: what plays, big buttons, analog VU meters, like a car mode. It is made for
a tablet on a stand, a phone in the car or a screen across the room. Up next and History stay one tap away, and so
does the album playing: its facts, its story and its tracklist.

### Prompts summary

1. A play mode UI that focuses on what is playing, with big buttons and a visualization like needles; queue and
   history must stay accessible; "almost like an auto mode".
2. Asked to see design plans before coding; the plan was shown and approved.
3. Make sure it fits a desktop display and a mobile in both orientations; album info must be easy to reach.

## Design

- **Levels from the file** (`server/meters.py`): the Evo cannot report what it plays, so the server measures each
  track with ffmpeg (astats per channel, windows of 1/20 s at 44.1 kHz): RMS for the needle, peak for the lamp. The
  file is only read, never converted. 4 bytes a frame ((dBFS + 60) * 4), base64 in JSON, at
  `/api/tracks/<id>/meters`. Measured on first use only (the screen asks for it), cached in `data/meters/` like the
  waveform (same cache helpers, now shared: `waveform.cached`, `file_key`, `prune_folder`), pruned past
  `METERS_CACHE_MB`. Under a second for a 5 minute track, about 9 s for a 74 minute mix on the Mac mini.
- **Needles** (`static/js/nowplaying.js`): the page reads the level at the playing position (the bar's smooth
  position, `_expected()`), so the meters work the same on any device. 0 VU is -14 dBFS RMS (measured on real tracks:
  they swing around -7..+1 and loud passages touch the red); the scale follows the voltage, as on a real VU meter. A
  spring (about 300 ms to a level, a small overshoot) moves each needle; the lamp lights on peaks above -1 dBFS. The
  meters face is lit while playing, dim when paused. Nothing is drawn when nothing moves.
- **Screen** (`#now`, over the page, under dialogs and the drawer): the cover, or the two meters made big (a button
  swaps them, remembered); title, artist, album, year, format and genre, the start of the album's story; a thick seek
  bar; previous, play and next at 60 to 124 px; like, volume - / + (within the device's limit), History, Album and
  Up next. It opens from an expand button on the player bar or the bar's title; Back, Escape or the close button
  closes it. The screen stays awake (Wake Lock: https or localhost only) and can go full screen where the browser
  allows it.
- **Fits any screen**: sizes come from container units of the screen's own box, so they follow the room left when the
  drawer opens beside it on a wide display. Wide (5:4 and wider): two columns. Tall: one column with a height budget
  (the panel needs about 520 px, the cover or the big meters take the rest); the small meters and the story show only
  where they fit, the Album tab has them otherwise. Short (a phone on its side): tighter, smaller buttons.
- **Album tab** in the drawer, between History and Up next (the past, now, the future): the playing album's cover,
  facts, tracklist (the playing track marked, a tap plays from there) and "About this album", with a link to the album
  page. It works from every page; the Now Playing screen opens it from the album name, the cover or its vinyl button.

## Changes

- `server/meters.py`: new; levels per channel, cache, pruning.
- `server/waveform.py`: the cache code is shared (`cached`, `file_key`, `prune_folder`); waveform behavior unchanged.
- `server/handler.py`: `GET /api/tracks/<id>/meters`.
- `static/js/nowplaying.js`: new; the screen, the meters, seeking, wake lock, full screen, keys.
- `static/index.html`: the screen, an expand button on the bar, the title opens the screen, the Album tab.
- `static/styles.css`: the screen's layout; three drawer tabs stay on one line on a phone.
- `static/js/album.js`: the Album tab (`loadDrawerAlbum`), `playingAlbum` cache, info refresh updates it.
- `static/js/history.js`, `static/js/player.js`: three drawer tabs, `loadDrawerTab`.
- `static/js/router.js`, `static/js/init.js`: `#now`.
- `demo/fake-data.js`, `demo/demo-data.js`, `demo/fake-api.js`, `tests/screenshots/fixtures.js`: invented levels
  (`metersJson`) for the demo and the screenshot tests.
- README (features, configuration, playing music, data layout), CLAUDE.md code map.

## Verification

- `tests/test_meters.py`: byte encoding, parsing (mono gives both sides), levels of a generated stereo file (a sine
  at -18 dBFS peak is -21 dBFS RMS, the right side 20 dB lower, silence below the floor), the endpoint, 404s, cache and
  pruning. All 157 unit tests pass, ruff, bandit.
- `tests/demo.test.js`: the demo's levels follow the server format (14 tests pass).
- Screenshot tests: the screen with cover and meters, big meters, the Album tab, opening from `#now` and closing with
  Escape and Back, every control inside the screen (desktop 1280x800 and mobile 390x844). The other screenshots changed
  only by the bar's new expand button.
- On the demo site (invented playback, nothing plays): no element outside the screen, and no scrolling, at 1920x1080
  with the drawer open, 1440x900, 1280x720, 1024x768, 768x1024, 375x812 and 812x375, in both cover and big meters mode.
- Levels measured on real tracks of the library to set 0 VU.
- Not checked on the Evo: how closely the needles follow its sound (its reported position drives them).

## Files modified

- `server/meters.py` (new), `server/waveform.py`, `server/handler.py`
- `static/js/nowplaying.js` (new), `static/js/album.js`, `static/js/history.js`, `static/js/player.js`,
  `static/js/router.js`, `static/js/init.js`, `static/index.html`, `static/styles.css`
- `demo/fake-data.js`, `demo/demo-data.js`, `demo/fake-api.js`
- `tests/test_meters.py` (new), `tests/demo.test.js`, `tests/screenshots/views.spec.js`, `tests/screenshots/fixtures.js`,
  `tests/screenshots/{desktop,mobile}/*.png`
- `README.md`, `CLAUDE.md`, `CHANGES/2026-12-07_feat-now-playing-screen.md`
