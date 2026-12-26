# A pause is answered as soon as the device took it

## Intent
After a pause the button changed some seconds late, and a button that does not change is pressed again.
**Prompts summary:** look whether the server itself takes seconds to pause, and answer as soon as the device took it.

## Design
- The Pause itself was sent at once, but its answer waited for the questions of a whole poll, one after the other: on a pretend device that takes half a second for each answer,
  3 seconds. Now the answer says "paused" when the device took the command, with the position of the clock.
- The poll comes right after, and puts the state right when the device says otherwise.
- A device that still says "playing" for a moment after it took the pause makes the button go back until the next poll, as before.
- Only for our own music while it plays. A track that was just started, another source and a refused pause wait for the poll as before.

## Changes
- `server/player.py`: `pause`.

## Verification
- `tests/test_pause_play.py`: no question before the answer, put right by the next poll, a poll from before the pause does not undo it, a pause right after another track was picked, the place
  in the track, and that the clock and the levelling do not go on from before the pause.
- All the Python tests, ruff and bandit. Not tried on a real device.

## Files modified
- `server/player.py`, `tests/test_pause_play.py`
