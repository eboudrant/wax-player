# fix: meters that move at quiet volumes: a careful full-scale estimate and a range switch

**Date:** 2026-12-07
**Type:** Fix

## Intent

After full scale moved to the max volume, the needles stopped moving on the Evo. The server had seen it only at 12, 14
and 16% (about 2 dB a step down there) and carried that slope up to 50%, which gave +2 dB; at 12% (-56 dB) the needles
then sat 58 dB below full scale, under the scale. And even with a right estimate, quiet listening is about 30 dB below
full scale, where a power meter barely moves.

### Prompts summary

1. "vu meter aren't moving?" The cause was found in the live state and settings; two fixes were proposed; "Yes, fix both".

## Design

- **Estimate** (`server/renderers.py`): above the volumes seen, the curve is taken to flatten: the slope of the last two
  readings, never more than 0.7 dB a step (the Evo went from about 2 dB a step near 12% to 0.7 between 16% and 26%).
  Below them, steeper (the slope of the first two, 1.5 dB a step if only one). The Evo's readings now give about -25 dB
  at 50%. `full_measured` says whether full scale was seen at the max volume itself; Settings shows "about -25 dB
  (estimated until played at 50)" until then.
- **Range switch** (`static/js/nowplaying.js`), as on an amp's meters: the meters become 10, 20, 30 or 40 dB more
  sensitive, the step that puts the track's loud passages (90th percentile of its RMS levels) between -13 and -3 dB on
  the scale. "range -30" in small text under "dB" on the face. A new track takes its range at once; a change within a
  track waits 2.5 s (a volume being turned), except when the needles would pin, which switches at once.

## Changes

- `server/renderers.py` (estimate, `full_measured`), `static/js/nowplaying.js` (range), `static/js/settings.js`.
- Demo and screenshot data (`full_measured`), README.

## Verification

- `tests/test_meters_sync.py`: the Evo's real readings (12, 14, 16%) give -25.2 dB at 50%, not +2; above and below the
  readings, measured at the max. 176 unit tests, ruff, bandit, 15 demo tests.
- Screenshot test: at 34 dB below full scale the meters switch to range -30, shown on the face; Settings shows the
  estimate. 97 pass.

## Files modified

- `server/renderers.py`, `static/js/nowplaying.js`, `static/js/settings.js`, `demo/fake-api.js`, `demo/fake-data.js`
- `tests/test_meters_sync.py`, `tests/demo.test.js`, `tests/screenshots/views.spec.js`,
  `tests/screenshots/{desktop,mobile}/*.png`, `README.md`, `CHANGES/2026-12-07_fix-meters-range.md`
