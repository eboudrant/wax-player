# A restart in the middle of a track counts one play

## Intent
The server starts again, after an update for example, while the device plays on. The track was then counted from the start again.
**Prompts summary:** review the code for faults one can meet in use, a restart in the middle among them, prove each one with a test, and fix it.

## Design
A play counts after half the track, or 4 minutes. What had been heard was forgotten at a restart, so:

- a long track, heard 5 minutes before and 5 after, made two plays
- heard 3 minutes before and 3 after, it made none

At its start the server finds the listens that were still open, and remembers them. When a device's first listen is in that same track, for the same person, and not before the
place where it was, that listen goes on: one row in the history, one play at most, also when the server starts again once more. A listen that had ended is never taken for it.
After more than 30 minutes of silence it gets a row of its own, as after any long pause, but no second play when the restart came before those 30 minutes were over.

A track that is started again, on the page or from its beginning, is another play as before.

The listening statistics had the same fault without a restart: a track paused for more than 30 minutes has two rows, and both said that they were the play. Only the row in
which it was made says so now. Rows written before stay as they are.

Still counted twice, all seldom: the place was moved back while the server was down; the device got another name meanwhile; a page that plays by itself, whose music has to be started
again; a start that follows another before the server has looked at the device; a pause of more than 30 minutes, then the restart, then Play, on a device that still holds the
track (most are asleep by then, and start it anew); the music that goes to another device in the middle of a track.

And one that is counted once instead of twice: a track on repeat, while the server is away for a whole round of it.

## Changes
- `server/history.py`: `setup` remembers the open listens, `cut_off` finds one again.
- `server/player.py`: `_go_on_after_a_start`, at the first listen; `_play_in`, the row that is the play.

## Verification
- `tests/test_history.py`: ten cases, among them 5 and 5, 3 and 3 minutes, two restarts, a pause over the restart, a track started over, one picked again, and a device that went on to a track
  that was stopped a week ago. Each looks at the plays and at the statistics.
- All the Python tests, ruff and bandit.

## Files modified
- `server/history.py`, `server/player.py`, `tests/test_history.py`
