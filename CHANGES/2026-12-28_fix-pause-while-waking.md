# fix: Pause wins while a device wakes up

## Intent
Prompts summary: Pause pressed while a device wakes up did not keep the music from starting. Pause wins: the music does not start, what was chosen stands ready, and Play starts it from its beginning.

## Design
A device in standby takes some seconds to wake up, and Play waits for it. A Pause pressed meanwhile went to a device that played nothing yet, and then the music started all the same.

Now a Pause (or Stop) in these seconds is for the music that waits:
- An album, a track of the queue or one of the history becomes the current track, and nothing is started. Play starts it from its beginning; a track of the history that was to go on where it stopped does so.
- Play, Next and Back that wake the device can be paused in the same way: all stays where it was.
- Play or Next pressed after the Pause, or other music chosen after it, starts as always. What was held never touches it.
- What a device plays by itself as it wakes up (its radio, say) is paused too, and Play is then for the music that was held.
- The device is told nothing new: it gets no track before Play. A device without a standby never waits, so nothing changes for it.
- What is left: when the server starts again between the Pause and Play, the device may go back to the track it had before.

## Changes
- `server/player.py`: `_wake_for`, `_holds`, `_hold`, `_stand_ready`, `_stays`, `_quiet`, `_pause`; `play_tracks`, `play_history`, `jump`, `resume`, `next`, `previous`, `pause`, `stop`, `go_to_sleep`

## Verification
- `tests/test_sleep.py`: each of these, against a pretend device that sleeps and wakes up. Not tried on a real device.

## Files modified
- the files above
