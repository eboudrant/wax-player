# The place of an episode after the server started again

## Intent
Prompts summary: with an episode in the queue, the server showed 0:00 after each start, also after an update, until somebody pressed Play.

## Design
- A queue that is read at the start gives its current episode the place where it goes on, as a device that slept has it. It never starts by itself.
- The device wins: one that played on meanwhile, or that is paused at a place of its own, says where it is.
- Songs begin at their beginning, as before. A queue that came to its end shows no place.

## Changes
- `Player._load_queue`, and the look at the device.

## Verification
- A test with a device that has nothing, that stopped, that is paused and that plays on; three starts in a row leave the place where it was.
- Not tried: a real player.

## Files modified
`server/player.py`, `tests/test_podcast_play.py`
