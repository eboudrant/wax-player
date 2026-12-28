# Shuffled, a track from the history keeps its place when the order comes back

## Intent
**Prompts summary:** read the server's code for faults, each with a test, and correct the small ones. This one is from the player.

## Design
- **The fault.** With shuffle on, a track played from the history, or reached with Previous at the start of the queue, came into the queue but not into the order that is kept for later. When shuffle was turned off it went to
  the very end, and as it was the one playing, the music stopped after it instead of going on with the queue.
- **Now** it is in both: before the track it was reached from with Previous, after it when played from the history. When the device refuses the track, both are as they were.
- **The demo** had the same fault, for "Play next" too, and did not shuffle an album that is played while shuffle is on. Tracks added at the end were
  missing in its kept order too. All of it now does what the server does.

## Changes
- `server/player.py`: `_insert`, used by `previous` and `play_history`
- `demo/fake-api.js`: `besideCurrent`, `queue/add`, and `play` with shuffle on

## Verification
- A test for the server and one for the demo that fail on the code before, and a second one for the demo, for tracks added at the end.

## Files modified
- `server/player.py`, `demo/fake-api.js`, `tests/test_player_logic.py`, `tests/demo.test.js`
