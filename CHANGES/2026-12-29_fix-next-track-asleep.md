# fix: a device put to sleep at the end of a track is not given the next one

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: look whether anything starts music on a device that sleeps, with nobody there.

## Design
A device that stops at the end of a track without going on by itself gets the next track from Wax Player. When it was switched off with its remote
in the last seconds of a track, and says "stopped" while it sleeps, it got the next one too. Now what the device says of its standby counts there:
nothing is sent, and Play goes on where the music was.

## Changes
- `server/player.py`: the fallback at a track's end looks at the standby

## Verification
- A test that fails without the change

## Files modified
- `server/player.py`, `tests/test_sleep.py`
