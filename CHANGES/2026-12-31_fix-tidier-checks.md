# Tidier checks of the numbers in a request

**Date:** 2026-12-31
**Type:** fix

## Intent
Prompts summary: small faults found while the code is read again are corrected, each with a test.

## Design
- The numbers in `track_ids` of the player's requests are looked at in one place, for music and episodes, as playlists already do. What a page or another client sends stays as it is.

## Changes
- `podcasts.to_queue`.

## Verification
- `tests/test_mixed_queue.py`: a new test, which fails without the change.

## Files modified
- `server/podcasts.py`, `tests/test_mixed_queue.py`
