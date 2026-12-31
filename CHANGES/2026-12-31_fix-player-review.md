# Faults of the player found by reading all of it

**Date:** 2026-12-31
**Type:** fix

## Intent
Prompts summary: a review of the whole code of the server and the page, first only read, then the real faults corrected with a failing test each where it can be done. This is the player's part.

## Design
Nothing in the API or on disk changes. `user_stopped` was believed after a restart although the device played; what a device is seen doing now counts, but for a few seconds after a stop or a pause of ours, and not once the sleep timer's hour is over. Only a track that began at the end of the one before, or that we started, and that nobody paused, counts as one the device cannot play.

## Changes
- The server starts again while music plays: it goes on starting the next track itself where a device does not (repeat one, an episode before or after music, a device without gapless), and the sleep timer's end holds. The same after Stop and Play on the device's own remote (but once the timer's hour has passed while the server was away), and for a device that was away for a while.
- A device that does not answer does not take the music: it goes on where it plays, and that is said.
- A track that has left the library is passed over, by itself and with Next and Back.
- A next track that was taken out of the queue does not play on a device that keeps a queue of its own.
- A next track that the device goes on to and cannot play is passed over and said, as one that the server starts.
- A stopped queue that moves to a device with something paused: Play is for the queue.
- After the sleep timer's last track, Play begins the next one at its start.
- When what another app played is over, the queue shows again.
- A queue changed in the last second before the server stops is kept.

## Verification
- `tests/test_player_logic.py`: tests for all of it but one, a stop near the end that stays a stop, fail on the code before; those for a pause or a stop at the change of two tracks guard the new rules (pretend devices).
- Not tried on a real device.

## Files modified
- `server/player.py`, `tests/test_player_logic.py`
