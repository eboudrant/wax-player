# What is chosen last while a device wakes up is what plays

## Intent
**Prompts summary:** look over the server for faults with two clients at once.

## Design
A device in standby takes some seconds to wake up. Play waits for it, and meanwhile the next command may find the device awake and be done first. Then the older one came after it:
- **Two albums chosen one after the other:** the first could take the place of the second.
- **Pause or Stop pressed meanwhile:** the music started all the same.

Now music that was asked for before does not start any more once other music was chosen, or Pause or Stop was pressed. The queue stays as the later command left it. The same goes for a track played from the history. A track
tapped in the queue had this already. "Next" changes nothing here: it is a step in the album that was asked for.

## Changes
- `server/player.py`: `_new_command(settles)`, `play_tracks`, `play_history`

## Verification
- `tests/test_sleep.py`: an album, a track of the history, Pause and Stop, each while the device wakes up; and "Next". The first two tests fail without the change.

## Files modified
- `server/player.py`, `tests/test_sleep.py`
