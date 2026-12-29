# What is chosen last while a device wakes up is what plays

## Intent
**Prompts summary:** look over the server for faults with two clients at once.

## Design
A device in standby takes some seconds to wake up. Play waits for it, and meanwhile the next command may find the device awake and be done first. Then the older one came after it:
of two albums chosen one after the other, the first could take the place of the second.

Now music that was asked for before does not start any more once other music was chosen. The queue stays as the later command left it. The same goes for a track played from the history, and for a track tapped in the queue,
which had half of this already. A tap on a track that is gone is no choice. "Next" changes nothing here: it is a step in the album that was asked for.

- **What is left:** Pause pressed while the device wakes up does not keep the music from starting, as before.

## Changes
- `server/player.py`: `_chooses`, `play_tracks`, `play_history`, `jump`

## Verification
- `tests/test_sleep.py`: an album, a track of the history, a track of the queue, one that is gone, and "Next", each while the device wakes up. The first fails without the change.

## Files modified
- `server/player.py`, `tests/test_sleep.py`
