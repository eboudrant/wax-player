# An episode that a client plays by itself gets its waveform

## Intent
An episode had no waveform however often it was listened to. Prompts summary: "the wave form isn't there".

## Design
The server makes one once an episode has played for half a minute, but it counted only what it plays itself. A client that plays an episode by itself tells
how far it is now and then (`POST /api/outbox`). Places that go on like playing, over half a minute of time and of the episode, the last one of just now, ask for
it too. A place alone does not: it may have been set by hand, or told days later. The other rules stay: at home only, for who follows the podcast, never in
private listening, one at a time, so many bytes in a day.
When the server has not seen the file yet, as the client has a copy of its own, it asks the publisher for it as it does for a new episode. What is made ahead of time waits while a client plays, as it does for what the server plays.

A publisher that did not answer is asked again after an hour, then after four and sixteen, and after a day from then on: a day at once was long for
whoever plays the episode again the same evening. What is wrong with the file itself waits for a day as before, and the limit of a day's bytes holds.

## Changes
- `server/outbox.py`: `_outlines`; `server/episodewave.py`: the file is looked at when nobody has; `server/episodeahead.py`: `client_plays`.
- `server/episodewave.py`: `_rest`; `coming` gives the part itself, so that a job that ends meanwhile harms nothing.

## Verification
- `tests/test_episode_lines.py` (fails before), `tests/test_episodewave.py`: from two places to a waveform.

## Files modified
- `server/outbox.py`, `server/episodewave.py`, `server/episodeahead.py`, tests
