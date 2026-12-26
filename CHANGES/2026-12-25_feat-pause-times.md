# The times of each pause and play, in the server's own log

## Intent
After a pause the music stops 1 to 2 seconds later. Is that the server, the way to it, or the device? Ordinary use should tell, without trials.
**Prompts summary:** one line in the server's log for each pause and play: when the command came, when the device took it, when it said that it is paused, and whether the command
waited for the player. Nothing sent anywhere, no title.

## Design
A line looks like this:

    21:14:03 pause: waited 0.40 s for the player, sent at 0.41 s, taken at 0.52 s, the device says so at 0.60 s

- All times count from the moment the command reached the server. What passes before that, on the way from the client, is not in it.
- "waited" is there only when the player was busy, for example giving the device its next track. "refused 2 times": the device said no, because it was
  still busy with the command before, or was as wanted already.
- "the device says so" is as exact as the questions of the player: right after a pause, then about once a second. A browser as the device is
  paused as soon as it is told: there the line does not say when the page went quiet.
- Each time belongs to its own command, also when two pauses cross. "then another command came": a later one, of any kind, took its place.
- Only a client's pause and play; not what the server does by itself. Always on: one line for each.

## Changes
- `server/pausetimes.py` (new), used by `server/player.py` and `server/handler.py`.

## Verification
- `tests/test_pause_times.py`: the line of a pause, a play, a refused, a failed and a replaced command, of one that waited, two that cross, and that no title is in it.
- All the Python tests, ruff and bandit. Not tried on a real device.

## Files modified
- `server/pausetimes.py`, `server/player.py`, `server/handler.py`, `tests/test_pause_times.py`, `CLAUDE.md`
