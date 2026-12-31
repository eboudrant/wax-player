# Compressed music: another track that is tapped begins at once

## Intent
Away from home, with music sent compressed: another track tapped while the first one was still being made waited about 3 seconds. Prompt, in short: stop
the old one, begin the new one at once.

## Design
One copy at a time is made for outside. One that nobody reads any more kept its turn for 3 seconds, as a client that jumps in a track also cuts its line and
asks again. Now the two are told apart:
- Somebody asked for the other track after (or half a second before) they left this one: they went on to it, and this one ends at once.
- The other one was asked for long before (the next track, fetched ahead): it may be a jump, so this one keeps its turn for 1 second.
- As before, a copy that somebody else wants too is not ended by it.

## Changes
`server/streamed.py`: `Job.idle`, `SOON`, `LEFT` 1 in place of 3.

## Verification
- New tests in `tests/test_streamed.py`; the first one failed before.
- Measured with made-up files of 5 minutes, another track tapped after 1.5 seconds, until a second of it can be read: 3.2 to 3.5 s before, 0.13 to 0.56 s now, on
  a slow processor (ffmpeg held at 8 and 20 times).

## Files modified
`server/streamed.py`, `tests/test_streamed.py`
