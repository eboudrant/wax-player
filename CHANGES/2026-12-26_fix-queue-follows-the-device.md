# One queue for all goes to the device that plays it

## Intent
With one queue for all devices, the queue had gone from a device to a phone, and the phone had left. Then somebody pressed Play on the device itself: it played on with what it still had. Every page went on
showing the phone, stopped, and the music ended after the tracks the device had been given.
**Prompts summary:** who plays our music has the queue. When the chosen player does not play and another device begins a track of ours by its own remote, the queue goes there, at that track and place, and
nothing is played anew. When the chosen player plays, nothing moves; other music never takes the queue.

## Design
- Each device that ever had a queue is asked every second already. When one plays a track that the chosen player's queue holds, and that player is quiet for three seconds, the queue goes there, as it does when
  a Sonos group gets another leader. Nothing is sent to the device that plays.
- The address of a track holds the number of its place in a queue, which is not given again as long as a saved queue holds it or a later one. So an old queue, another server of the house or a radio does not take it, and a queue that was changed since still does.
- A device that has not done the Stop of a move yet does not take the queue back: it has to have been quiet once. And while both play, a pause of the chosen one moves nothing either.
- The chosen player on a radio or another source plays too: nothing moves. One that vanished while it played counts as playing until it is given up, after some minutes. A button pressed for
  the chosen player starts the three seconds anew.
- With a queue for each device nothing changes: each keeps its own.

## Changes
- `server/player.py`: `_played_by_hand`, asked at the end of a poll; `Player._plays_already`, which the Sonos case uses too; `Player._entry_pos`.

## Verification
- Eleven new tests with pretend devices; those of the move fail without the change, with the phone shown as stopped. All Python tests.
- Not tried on a real device.

## Files modified
`server/player.py`, `tests/test_zones.py`
