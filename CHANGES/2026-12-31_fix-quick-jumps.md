# Several quick jumps in an episode

## Intent
Prompts, in short: several quick taps on "30 seconds forward" in a podcast gave "nothing is playing that can be moved", while it played.

## Design
For each jump a device opens the file anew, an episode at its publisher. It may say meanwhile that it stopped, or that it has nothing. The server took
that as a stop on the device: the next jump was refused, and the page showed a stopped player.

After a seek that the device took, such a silence is now no news for at most 10 seconds: the player shows that it loads, at the place of the jump, and the next
jump counts from there. It is believed at once when the track is over, when another source plays, and after a Stop or a Pause of ours. Somebody who stops
the device by its own remote just after a jump sees it here a few seconds later.

## Changes
- `server/player.py`: `Sought`, `_silent_after_a_seek`, asked at each look at the device.

## Verification
- `tests/test_player_logic.py`: five ways of being silent, each with three jumps, failed before; a device that stays silent has stopped; Stop after a jump;
  a jump to the end. With a pretend device only: which of these a real one says is not known.

## Files modified
`server/player.py`, `tests/test_player_logic.py`
