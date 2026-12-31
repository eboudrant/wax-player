# The levels of a track are read behind everything else

**Date:** 2026-12-31
**Type:** fix

## Intent
Prompts summary: the levels of a track are soon asked for more often; reading them must not take the processor from what plays, nor hold up a waveform somebody waits for.

## Design
- ffmpeg reads the levels with a low priority (`nice`, 10), as the loudness pass does: behind playing, scans and waveforms.
- The waveform keeps the normal priority. Somebody looks at it, and on a processor with no time left a low priority would make it up to about nine times slower
  (how Linux shares its time between priority 0 and 10; not measured).
- One reading of levels at a time at home. Waveforms and levels share two places; two slow readings of levels would have kept a waveform waiting. Outside has a turn
  of its own as before, and home does not wait for it.
- `nice` and not `preexec_fn`, which can hang a child where there are many threads.

## Changes
- `server/meters.py`: `_behind`, `_turn`. `server/waveform.py`: `cached` takes a turn to wait for.

## Verification
- `tests/test_meters.py`: the priority ffmpeg has, one reading at a time, a waveform that finds a place while three levels are wanted, and home not waiting for outside.

## Files modified
- `server/meters.py`, `server/waveform.py`, `tests/test_meters.py`
