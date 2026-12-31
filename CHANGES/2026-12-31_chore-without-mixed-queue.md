# The queue with episodes waits for a later release

**Date:** 2026-12-31
**Type:** chore

## Intent
Prompts summary: a change of the player for something that nobody can see yet should not go out with the next release.

## Design
The merge of the player for a mixed queue is reverted by git alone, and comes back by a revert of this one after the release. Nothing in it was found to be wrong.

## Changes
- All files but this note are those of the commit before that merge (1e469241).

## Verification
- `git diff 1e469241` shows this note only.

## Files modified
- What that merge had changed: `server/player.py`, `server/podcasts.py`, `server/calibrate.py`, `server/devicetest.py`, `server.py` and their tests
