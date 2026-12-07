# feat: volume levelling between albums (album gain), through the device's volume

**Date:** 2026-12-07
**Type:** Feature

## Intent

Albums mastered at different loudness play at about the same level, as Roon's volume levelling does, without ever
changing a file.

### Prompts summary

1. Asked how the sound compares with Roon (same bits on the Evo; Roon's levelling and DSP missing), then "can we do
   Volume levelling between tracks?". The plan (album gain through the device's volume) was approved.
2. "If there are some open source library we can use, go ahead": ffmpeg's ebur128 filter is the EBU R128 reference
   (as libebur128, used by rsgain and loudgain); no new dependency.

## Design

- **Album loudness** (`server/loudness.py`): from ReplayGain album tags when every track has the same one (ReplayGain
  2.0: -18 LUFS minus the gain), else measured with ffmpeg `ebur128` track by track (files only read, low priority),
  the album's loudness being the duration-weighted energy mean. Kept in user.db (`u.album_loudness`, by album key,
  with the track count: a changed album is measured again; dropped when albums are regrouped). Gain = -14 LUFS minus
  the loudness, at most +6 dB.
- **When**: the album about to play first (asked when it is next in the queue or starts), and a background pass over
  the library, newest albums first, only while levelling is on for a device.
- **Applying** (`server/levelling.py`, one `Leveller` per zone): the device's volume step closest to the listener's
  volume + the album's gain (the device's dB per step from the steps seen, `renderers.db_at_step` / `step_for_db`),
  never above the max volume. Album gain: within an album the volume never moves. Timing: before Play when wax-player
  starts the album; at the end of the previous album as heard (precise position + the device's sound delay) when the
  device goes on by itself (gapless); else at the poll that sees the new album. Right after a change, the device's
  reading corrects the gain really applied; later readings are the listener's volume (the knob, the app, the
  WiimKnob). The gain applied is kept in settings, so a restart in the middle of an album does not mistake it for the
  listener's volume. Turned off: the listener's volume comes back.
- **UI**: Settings > Devices > Levelling (off by default); the Now Playing screen's facts line says "levelled -3.5 dB"
  (or "measuring this album").
- A browser's volume is its page gain (exact dB per step).

## Changes

- `server/loudness.py`, `server/levelling.py` (new); `server/player.py` (`lev`, levelling before Play, timed for the
  next album, readings, state); `server/renderers.py` (`db_at_step`, `step_for_db`, levelling in the device list);
  `server/handler.py` (`POST /api/renderers/levelling`); `server/database.py`, `server/userdata.py`; `server.py`.
- `static/js/settings.js`, `static/js/nowplaying.js`. Demo (invented gains) and screenshot data. README, CLAUDE.md.

## Verification

- `tests/test_levelling.py`: gain and album loudness maths, the ffmpeg summary, an R128 measurement of a generated
  tone (-21 LUFS), ReplayGain tags read, an unknown album asked for; on a simulated device with a 1 dB-a-step volume:
  the album's volume set before Play, the knob moving the listener's volume, never above the max volume, the gain
  really applied read back, turned off gives the volume back, a timed gapless change, a restart mid-album. 188 unit
  tests, ruff, bandit, 16 demo tests, 97 screenshot tests.
- Measured on a real track of the library (-36.7 LUFS, a quiet intro) in 0.3 s.
- Not tried on the Evo: wax-player never changed its volume for this; levelling is off until the owner turns it on.

## Files modified

- `server/loudness.py`, `server/levelling.py`, `server/player.py`, `server/renderers.py`, `server/handler.py`,
  `server/database.py`, `server/userdata.py`, `server.py`
- `static/js/settings.js`, `static/js/nowplaying.js`, `demo/fake-api.js`, `demo/fake-data.js`
- `tests/test_levelling.py`, `tests/demo.test.js`, `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/*.png`
- `README.md`, `CLAUDE.md`, `CHANGES/2026-12-07_feat-volume-levelling.md`
