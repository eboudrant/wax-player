# The player: two things at the same moment

## Intent
Prompts summary: the server was read through for what goes wrong when two things happen in the same moment. These are the player's.

## Design
- Where a track is at this moment is kept as one value that never changes and is put in place of the one before. A seek, a pause or the end of a calibration in the moment in which it was read could end the
  thread that follows a device: it was not followed any more until the next start. An error about when to look again does not end that thread either.
- What another request may take away meanwhile (the sleep timer, the group of a speaker, the queue) is read once.

## Verification
- `tests/test_player_logic.py`: each of these moments made to happen.

## Files modified
`server/player.py`, `server/calibrate.py`, `server/sleeptimer.py`, `tests/test_player_logic.py`
