# fix: review before 0.6.0: levelling after a restart, during a pause, with a folder offline

**Date:** 2026-12-08
**Type:** Fix

## Intent

The careful review before a release, over what changed since v0.5.0 (volume levelling, duplicate albums). Three
levelling issues, none seen in use yet; the duplicate check had none.

### Prompts summary

1. "release it" (0.6.0): review first, fix what it finds, bump the plugin version, then release.

## Design

- **A restart during another album**: the gain set last is kept in settings. It was used only when the same album
  still played; otherwise the volume holding that gain was taken as the listener's own, and the next album's gain went
  on top (after a +6 dB album, up to +12 dB, the max volume still capping it). Now the first reading always removes the
  gain set last, and the album playing is levelled from the listener's volume.
- **A pause near the end of an album**: the timer of a gapless album change still fired and moved the volume while
  paused. Paused, it now does nothing and clears itself; after Play, the next poll times it again.
- **A folder offline** (a share not mounted): measuring an album whose files are not there stored "could not be
  measured", and the background pass did this for the whole folder, never trying again. Now nothing is stored: the
  album is measured when its files are back.
- Plugin version 0.6.0 (`.claude-plugin/plugin.json`) for the release.

## Changes

- `server/levelling.py`: `observe` (first reading), `_at_boundary` (the timer).
- `server/loudness.py`: `measure_album` stops when a file is missing.
- `.claude-plugin/plugin.json`: 0.6.0.

## Verification

- `tests/test_levelling.py`: a restart during another album, a pause before the boundary, an unavailable folder.
- `ruff format`, `ruff check`, `bandit`, the full unittest suite.

## Files modified

- `server/levelling.py`, `server/loudness.py`, `tests/test_levelling.py`
- `.claude-plugin/plugin.json`
