# The volume that is told is the last one known

## Intent
Now and then the volume shown was an older one for a moment. A step up or down that started from it went to a wrong level.
**Prompts summary:** a client that has just changed the volume cannot tell that the volume in an answer is an older one; is it worth a repair, and which?

## Design
Two ways led there, and neither needs a new field in the API: the server knew better.
- While a command is on its way to a slow device, whoever looks gets what was known just before. That was what the same person's last look had seen, so a change made since was missing, and after a long pause it could be very old.
- A reading of the device that began before a change of the volume could arrive after it, and put the old level back for a second.

## Changes
- `Player.glance` gives the last known volume with the last known state, and that state is good for ten seconds. Who looks after a longer pause waits for the answer, as at a first look.
- `Player.set_volume` numbers its changes: a reading from before one no longer counts for the volume. Until the device has answered, the volume is the one asked for.

## Verification
- Three new tests; without the change the first gets 30 in place of 45, and so does the one with the late reading.
- All Python tests.

## Files modified
`server/player.py`, `tests/test_player_logic.py`
