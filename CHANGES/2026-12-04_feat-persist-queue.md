# feat: keep the play queue across server restarts

**Date:** 2026-12-04
**Type:** Feature

## Intent

The queue lived only in memory: every server restart (an update, a crash, the Mac rebooting) emptied it. It happened
twice in one evening of testing, with 5 and then 12 tracks queued.

### Prompts summary

1. While the owner was away, Claude restarted the server to deploy new features and the paused queue was lost; keeping
   the queue across restarts was the follow-up from the backlog.

## Design

- The player writes `data/queue.json` (atomic write) whenever the queue version changes: edits, track changes, a new
  album. It stores track **paths** and the current position, not database ids, so it survives a rebuilt library.
- At startup the queue comes back at the same position, **paused**: wax-player never starts playing by itself. Press
  play to continue. Tracks no longer in the library are skipped and the position follows.
- Players created without a file (tests) keep nothing, so tests stay independent.

## Changes

### `server/player.py`, `server/database.py`
- `queue_file`, `_load_queue()`, `_save_queue()` from the poll loop; `track_paths()`, `track_ids_by_path()`.

### `tests/test_player.py`
- Save and restore by path, position kept, paused, missing tracks skipped, no file means nothing restored.

## Verification

- `python -m unittest discover -s tests`: 31 tests pass; ruff, bandit clean.

## Files modified

| File | Change |
|------|--------|
| `server/player.py` | Save and restore the queue |
| `server/database.py` | Path and id lookups |
| `tests/test_player.py` | Restart test |
