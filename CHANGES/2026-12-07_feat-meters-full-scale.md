# feat: meters in dB with full scale at the max volume; the bar's cover opens the full player

**Date:** 2026-12-07
**Type:** Feature

## Intent

With the needles following the volume, the reference was the first volume seen: at the max volume (capped at 50 on the
Evo, half of what the amp can do) the needles sat in the red, and at low volume below the scale, whose VU range is only
23 dB. Like an amp's output meters, full scale should be the device's max volume, on a wider scale, with the unit on the
face instead of "VU". The cover of the player bar should open the full player.

### Prompts summary

1. The bar's cover should open the full player too.
2. Remove "VU" from the meters and show the unit; "write dB in small text".
3. Why the needles are in the red at high volume and below the scale at low volume, with a max of 50 (capped). Chosen
   from two questions: a wide dB scale, and full scale at the max volume.

## Design

- **Scale**: -40 to +3 dB in even steps (as an amp's power meter), red from 0, "dB" in small text on the face. 0 dB is a
  loud passage (-14 dBFS RMS) at the device's max volume; each dB the volume is lower moves the needles a dB lower; turned
  up beyond the max on the device itself, they go further into the red. The needle swing stays the VU one (300 ms).
- **Full scale** (`server/renderers.py`): the device's dB at its max volume (Settings). The poll notes each volume step
  with its dB as StreamMagic reports them (`learn_volume`, saved only when new, muted steps ignored); the dB at the max
  comes from those: as seen, on a straight line between two readings, or with the slope of the nearest two beyond them
  (one reading: 1 dB a step, guessed). A browser's is its gain (20 log10). Changing the max volume moves full scale.
- The reference volume setting and "Use the current volume" are gone; Settings shows "Full scale at volume 50: -15 dB".
- **Bar**: its cover opens the Now Playing screen (the album is one tap away there).

## Changes

- `server/renderers.py` (`learn_volume`, `full_scale_db`, meter settings with `full_db`), `server/streammagic.py`
  (`volume_percent`), `server/player.py` (learning in the poll, no more automatic reference), `server/handler.py`.
- `static/js/nowplaying.js` (scale, unit, gain), `static/js/player.js` (cover), `static/js/settings.js`,
  `static/index.html`. Demo and screenshot data. README.

## Verification

- `tests/test_meters_sync.py`: full scale from one, two and surrounding readings of the Evo (10% at -60 dB, 26% at -42 dB:
  50% about -15 dB), a muted step ignored, the browser's gain, the poll learning from StreamMagic. 175 unit tests, ruff,
  bandit, 15 demo tests, 95 screenshot tests (meters and settings images updated).

## Files modified

- `server/renderers.py`, `server/streammagic.py`, `server/player.py`, `server/handler.py`
- `static/js/nowplaying.js`, `static/js/player.js`, `static/js/settings.js`, `static/index.html`
- `demo/fake-api.js`, `demo/fake-data.js`, `tests/test_meters_sync.py`, `tests/demo.test.js`,
  `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/*.png`, `README.md`
- `CHANGES/2026-12-07_feat-meters-full-scale.md`
