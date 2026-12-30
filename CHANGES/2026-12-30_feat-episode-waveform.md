# An episode has its waveform

## Intent
An episode of a podcast had a plain seek bar, as its sound is only passed on while it plays. Now it gets a waveform like a track, some minutes after it was
first played.

Prompts summary: a waveform for episodes would be nice, made on the server when one starts. Yes to fetching each episode a second time for it.

## Design
- What plays arrives as fast as it is heard, and an outline needs all of the sound. So the whole episode is fetched once more, measured, and deleted. Only the
  outline is kept: 1000 numbers in `library.db`.
- Only the player asks for one, after 30 seconds of an episode that somebody plays at home who follows the podcast. Not in private listening: the others would see
  the waveform. Looking at a page, or asking for the waveform, starts nothing.
- It is fetched at 4 Mbit/s at most, so that what plays keeps its part of the line: some minutes for an episode of an hour.
- One at a time, of 600 MB at most, 3 GB in a day, with room on the disk for three times the file. One that fails is tried again a day later.
- It must be the file that plays, from the same place and of the same size: a publisher may put other advertising in each time, and the outline would then
  stand in the wrong places.
- ffmpeg reads the finished file only, never an address. It is told the kind of file, found by its first bytes, may open nothing else, knows a few kinds of
  sound, has a time limit and the lowest priority.
- The outline belongs to the episode's key in its feed, not to its number, and goes with the podcast.
- `/api/player` says when it is there (`waveform`), so the seek bar changes while the episode plays. No new request.
- The seek bar of an episode is as high as one with a waveform from the start, so nothing moves when it comes. It fades in, and waits while a finger is on the bar.
  In the small bar an episode's times stand under the line, which they would hide at its ends.
- `WAVEFORM=0`, or podcasts turned off: none is made.

## Changes
- The waveform of an episode in the player bar and on Now Playing. The time left stays at the right.

## Verification
- `python3 tools/run_tests.py episodewave podcast outward`: an invented podcast, a pretend internet, the real ffmpeg; lists and scripts sent as sound, files cut off, a full
  disk, podcasts turned off in the middle.
- A page test: the waveform comes while the episode plays. Looked at in both sizes.
- Measured with invented sound: two hours read in 23 s by the image's ffmpeg (7.1.6) with half a processor. An episode of three hours went on playing without a longer
  wait while its waveform was made (60 ms, as before); the file on the disk was as large as the episode and gone afterwards. Not measured on a NAS, not tried with a
  real podcast.
- `tests/docker-outline.sh`, part of the image's checks: the same tests with the image's own ffmpeg, and two hours of sound read with half a processor.

## Files modified
- `server/episodewave.py` (new), `server/outward.py`, `server/podcasts.py`, `server/player.py`, `server/handler.py`, `server/database.py`, `server/backup.py`, `server.py`
- `static/js/waveform.js`, `demo/fake-api.js`, `shared/`, `docs/using.md`, `docs/configuration.md`, `CLAUDE.md`
- `tests/test_episodewave.py` (new), `tests/test_podcast_play.py`, `tests/test_outward.py`, `tests/screenshots/`, `tests/docker-outline.sh` (new),
  `tests/docker-smoke-all.sh`
