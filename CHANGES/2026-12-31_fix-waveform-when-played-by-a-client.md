# An episode that a client plays by itself gets its waveform

## Intent
An episode had no waveform however often it was listened to. Prompts summary: "the wave form isn't there".

## Design
The server makes one once an episode has played for half a minute, but it counted only what it plays itself. A client that plays an episode by itself tells
how far it is now and then (`POST /api/outbox`). Two such places that go on like playing, half a minute apart in all and the last one of just now, ask for
it too. A place alone does not: it may have been set by hand, or told days later. The other rules stay: at home only, for who follows the podcast, never in
private listening, one at a time, so many bytes in a day.
When the server has not seen the file yet, as the client has a copy of its own, it asks the publisher for it as it does for a new episode.

## Changes
- `server/outbox.py`: `_outlines`; `server/episodewave.py`: the file is looked at when nobody has.

## Verification
- `tests/test_episode_lines.py` (fails before), `tests/test_episodewave.py`: from two places to a waveform.

## Files modified
- `server/outbox.py`, `server/episodewave.py`, tests
