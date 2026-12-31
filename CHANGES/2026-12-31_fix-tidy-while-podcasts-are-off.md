# What belongs to a podcast that was left goes after 30 days, also while podcasts are off

**Date:** 2026-12-31
**Type:** fix

## Intent
Prompts summary: places, likes and bookmarks in a podcast that somebody no longer follows are kept for 30 days. While podcasts were switched off, or with `METADATA_ONLINE=0`, they stayed until the server started again.

## Design
The cleaning asks nobody outside, so it does not wait for the switch. A podcast that is followed keeps everything, however long podcasts are off.

## Changes
- The cleaning runs every six hours, whatever the switch and `METADATA_ONLINE` say. Feeds and pictures are asked for only as before.
- A cleaning that fails is undone whole, and tried again six hours later.

## Verification
- `tests/test_podcasts.py`: with podcasts on and off, online and not; it fails on the code before.

## Files modified
- `server/podcasts.py`, `tests/test_podcasts.py`
