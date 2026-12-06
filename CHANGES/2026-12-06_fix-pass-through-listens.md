# fix: tracks passed through quickly are not kept in the history

**Date:** 2026-12-06
**Type:** Fix

## Intent

This commit was pushed to the listening history PR (#45) after auto-merge had already merged it, so it never reached
`main`. Same change, in its own PR.

### Prompts summary

1. Asked to test the history on the Evo. The test showed each quick Back press leaving a "skipped at 0:01" row.

## Design

- A skip with less than 5 s heard (`history.PASS_THROUGH`) is navigation, not a listen: the row is deleted instead of
  closed as skipped, unless it already counted as a play.
- The time between two polls is clamped to 0 or more, so a clock set back never counts as listening.
- The demo fake API drops the same short skips.

## Changes

- `server/history.py`: `PASS_THROUGH` and `discard()`.
- `server/player.py`: `_close_listen` discards short skips; the elapsed time between polls is clamped.
- `demo/fake-api.js`: `closeListen` drops skips under 5 s.
- `tests/test_history.py`: `test_12_tracks_passed_through_quickly_are_not_kept`.

## Verification

- On the Evo (live server): a skip at 0:14 was recorded; Stop recorded "stopped at 0:43" and Play resumed there;
  three quick Back presses walked the last three listens and Forward came back. The quick presses left rows before
  this fix. The volume was never changed.
- Unit tests, ruff, bandit, `node --test tests/demo.test.js`.

## Files modified

- `server/history.py`
- `server/player.py`
- `demo/fake-api.js`
- `tests/test_history.py`
