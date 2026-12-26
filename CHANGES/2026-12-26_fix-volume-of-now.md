# The volume that is told is the last one known

## Intent
Now and then the volume shown was an older one for a moment. A step up or down that started from it went to a wrong level.
**Prompts summary:** a client that has just changed the volume cannot tell that the volume in an answer is an older one; is it worth a repair, and which?

## Design
Two ways led there, and neither needs a new field in the API: the server knew better.
- While a command is on its way to a slow device, whoever looks gets what was known just before. That was what the same person's last look had seen, so a change made since was missing, and after a long pause it could be very old.
- A reading of the device that began before a change of the volume could arrive after it, and put the old level back for a second.

## Changes
- `Player.glance` gives the last known volume with the last known state, and that state is good for ten seconds. Who looks after a longer pause, while a command is on its way, waits for it, as at a first look.
- `Player.volume_is` numbers the changes, those of the levelling between albums too: a reading from before one no longer counts for the volume. Once the device has taken a change, the volume is the one asked for until the next reading, and its dB go along. It has a small lock of its own, so that it does not wait for the command.

## Verification
- New tests: a change before and during a command, a late reading, the levelling. Without the change they get 30 in place of 45.
- All Python tests.

## Files modified
`server/player.py`, `server/levelling.py`, `tests/test_player_logic.py`
