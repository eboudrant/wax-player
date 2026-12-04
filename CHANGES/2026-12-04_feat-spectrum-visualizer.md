# Spectrum visualizer in the player bar

## Intent
The owner asked for a visualization of the playing track's audio, "like some other player do, a sort of histogram".

## Design
- The music plays on the renderer (the Evo), not in the browser, so there is no live audio to analyse in the page.
  The server computes each track's spectrum once with ffmpeg and the bars follow the playback position instead.
- `server/spectrum.py`: `showspectrumpic` over the whole track (mono, log frequency scale from 30 Hz to 16 kHz, 1024 rows
  for a good bass resolution) scaled down by ffmpeg to 32 bands, 10 frames per second (fewer for very long mixes,
  at most 30,000 frames). About 0.7 s for a 7 minute FLAC on the Mac mini; about 100 KB per track.
- Cached in `data/spectrum/`, keyed by the resolved path, size and mtime; least recently used files are pruned past
  `SPECTRUM_CACHE_MB` (300). Two ffmpeg runs at most at a time, one computation per track even with parallel requests.
- The next track is computed in the background when it is queued on the renderer, so the bars are ready at the change.
- `GET /api/tracks/<id>/spectrum` serves a small binary format (header + frames x bands bytes).
- `static/js/visualizer.js`: a canvas in the now-playing bar (tablet and desktop widths). The position is estimated
  between polls (the renderer reports whole seconds) and only re-anchored when it drifts. Each track is normalized to
  its own loud parts, highs are lifted a little, bars have a quick attack, a slower release and falling peak caps.
  The animation stops when nothing plays or the bar is hidden.
- `SPECTRUM=0` turns it off.

## Changes
- New `server/spectrum.py`, `static/js/visualizer.js`, `tests/test_spectrum.py`.
- `server/handler.py`: the spectrum route. `server/player.py`: prefetch when a track is sent to the renderer.
- `server/config.py`: `SPECTRUM`. `static/index.html`, `static/styles.css`, `static/js/player.js`: canvas and hook.
- Screenshot fixtures: an invented spectrum in the mocked API; new test that the bars are drawn.

## Verification
- `tests/test_spectrum.py`: a 1 kHz tone lights the expected band and not the bass, frame counts for long tracks,
  endpoint, cache, pruning, garbage refused.
- On the local server: a real track's spectrum in 0.84 s, 7 ms from the cache; the bars animated in the browser
  (driven with a fake state, nothing was played on the renderer).
- Screenshot baselines regenerated (desktop shows the bars); two runs in a row pass.

## Files modified
- `server/spectrum.py`, `server/handler.py`, `server/player.py`, `server/config.py`
- `static/js/visualizer.js`, `static/js/player.js`, `static/index.html`, `static/styles.css`
- `tests/test_spectrum.py`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, `tests/screenshots/desktop/*.png`
- `README.md`, `CHANGES/2026-12-04_feat-spectrum-visualizer.md`
