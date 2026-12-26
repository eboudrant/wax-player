# A restart in the middle of a track counts one play

## Intent
The server starts again, after an update for example, while the device plays on. The track was then counted from the start again.
**Prompts summary:** review the code for faults one can meet in use, a restart in the middle among them, prove each one with a test, and fix it.

## Design
A play counts after half the track, or 4 minutes. What had been heard was forgotten at a restart, so:

- a long track, heard 5 minutes before and 5 after, made two plays
- heard 3 minutes before and 3 after, it made none

When the server finds the device in the middle of a track at its first look, it goes on from what the history says of it. Only when the last listen of that track on that
device was cut off, and not further on than the device is now. A track that is started again, on the page or from its beginning, is another play as before.

The history still shows two rows, one until the restart and one after it.

## Changes
- `server/history.py`: `went_on`. `server/player.py`: `_count_listening` asks it once, at the first look.

## Verification
- `tests/test_history.py`: five cases, with 5 and 5, 3 and 3, 1 and 1 minutes, a track started over, and one picked again. The first two fail with the code of before.
- All the Python tests, ruff and bandit.

## Files modified
- `server/history.py`, `server/player.py`, `tests/test_history.py`
