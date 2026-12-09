# fix: volume levelling ignores impossible readings and gains (the Evo was set to volume 1)

## Intent
Starting an album from wax-player left the Evo nearly silent: its volume was at 1.

Prompts summary:
- "I was on a different source and just started playing from wax-player, the source on evo didn't change", then
  "oh it is, volume was lowered maybe"

## Design
- The Evo had switched to its Media Library input (read from it: source MEDIA_PLAYER, playing) at volume 1. The saved
  levelling gain (data/settings.json levelling_applied) was 21474695.5 dB, about the largest 32-bit integer over 100:
  the backups show it fine on Dec 8 (-1.5 dB) and already like this by 00:34 on Dec 9. A reading that was not a volume
  (a placeholder for "unknown") had been taken for one: the gain became absurd, so the listener's volume worked out as
  minus millions of dB, and every album start set the lowest step.
- Readings outside -120..+30 dB are not volumes: StreamMagic's zone and the leveller ignore them. A gain outside
  -25..+7 dB (the boost is at most 6 dB, the loudest masters need about -12) is not taken: not from a reading after our
  change, not from the saved state after a restart; a bad number already in memory starts again from the next
  reading. A gain applied is kept within -24..+6 dB, and with no plausible listener's volume nothing is set.
- On the next restart the bad saved gain is ignored: levelling starts from the volume the Evo has then.

## Changes
- `server/levelling.py`: `DB_RANGE`, `MIN_GAIN`, `_plausible_db`, `_plausible_gain`; `observe` and `_apply` use them.
- `server/streammagic.py`: `zone` gives no volume_db outside -120..+30.
- `tests/test_levelling.py`: `test_a_bad_reading_or_saved_gain_never_drops_the_volume`.

## Verification
- The test: a placeholder reading is ignored; one right after our change keeps the gain applied; a restart with the bad
  gain saved starts from the volume as it is; a bad number already in memory is dropped; the next album is levelled
  from the real volume (step 32, not 1). It fails on the code before this change.
- `python -m unittest discover -s tests`, ruff, bandit: pass.

## Files modified
- `server/levelling.py`, `server/streammagic.py`, `tests/test_levelling.py`, `CHANGES/2026-12-09_fix-levelling-bad-readings.md`
