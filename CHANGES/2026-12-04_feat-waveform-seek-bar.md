# Waveform seek bar, SoundCloud style

## Intent
The owner shared a SoundCloud player and asked for that kind of track visualization instead of the animated spectrum
bars: the outline of the whole track, mirrored bars, the played part highlighted, the track length at the end.
Prompt summary: "for the track visualization I was thinking something like soundcloud" (with a screenshot).

## Design
- `server/waveform.py` replaces `server/spectrum.py`. ffmpeg's `astats` filter measures the loudness (RMS) of 1000
  equal slices of the track, in dB, scaled to the track's loudest slice over 36 dB. About 0.35 s for a 5 minute
  track, 3.4 s for a one hour mix; about 4 KB of JSON per track, cached in `data/waveform/` (LRU, `WAVEFORM_CACHE_MB`,
  default 100). Still computed ahead for the next track when it is queued on the renderer.
- `GET /api/tracks/<id>/waveform` -> `{"duration", "points"}` (replaces `/spectrum`).
- `static/js/waveform.js` replaces `visualizer.js`. The seek bar becomes the waveform once loaded: 2 px bars, a
  reflection under the base line, played part in the accent color, the part up to the mouse lighter on hover, current
  time and length at both ends. Click or drag to seek, as before (same seek code in `player.js`). Heights go through a
  curve so loud and quiet passages stand apart on loud masters.
- No waveform (another source, an unreadable file): the plain line with its thumb stays.
- The bar is 46 px taller with the waveform: dialogs keep clear of it (desktop), and the full-screen dialogs on phones
  pad their end so the last tracks stay reachable.
- `SPECTRUM` setting replaced by `WAVEFORM` (`WAVEFORM=0` turns it off). The old `data/spectrum/` cache is unused and
  can be deleted.

## Changes
- New `server/waveform.py`, `static/js/waveform.js`, `tests/test_waveform.py`; removed the spectrum files.
- `server/handler.py`, `server/player.py`, `server/config.py`, `static/index.html`, `static/styles.css`,
  `static/js/player.js`, `static/js/init.js`, `README.md`.
- Screenshot fixtures: invented waveform in the mocked API; tests for the waveform and for the plain line fallback.

## Verification
- `tests/test_waveform.py`: scaling and parsing, a loud then quiet tone shows the step, endpoint, cache, prune.
- Checked in the browser on a separate test server (own data copy, no device, port 8790) with real tracks from the
  library, desktop and phone widths, hover; the live server was left alone because music was playing.
- Screenshot baselines regenerated (mobile and desktop); two runs in a row pass. 66 Python tests pass.

## Files modified
- `server/waveform.py`, `server/handler.py`, `server/player.py`, `server/config.py`, (removed `server/spectrum.py`)
- `static/js/waveform.js`, `static/js/player.js`, `static/js/init.js`, `static/index.html`, `static/styles.css`
  (removed `static/js/visualizer.js`)
- `tests/test_waveform.py` (removed `tests/test_spectrum.py`), `tests/screenshots/*`
- `README.md`, `CHANGES/2026-12-04_feat-waveform-seek-bar.md`
