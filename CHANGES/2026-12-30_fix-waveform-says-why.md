# The log says why an episode has no waveform

## Intent
Prompts summary: "the plain bar stays, no waveform so far". Nobody could tell why: the server had two lines about it, and Python shows no line below a warning unless it is told to.

## Design
- The server prints what its parts tell: that an episode is fetched for its waveform and how large it is, that it has one, or why it gets none. No title and no address.
- A download that a stop of the server cut off, as for an update, is tried again after ten minutes. It was a day, as for one that failed.
- What failed by itself still waits for a day, also when the server ended without a stop.

## Changes
- `server.py` (`_say_in_the_log`), `server/episodewave.py` (`stop`, `_sooner`).

## Verification
- `tests/test_episodewave.py`: the lines in the log, a stop in the middle, and a stop that takes no waveform away. The first two failed before.

## Files modified
- `server.py`, `server/episodewave.py`, `tests/test_episodewave.py`
