# What the file of an episode is

## Intent
Prompts summary: "could we have the audio quality", "on podcast". A track says "FLAC 24/96"; an episode said nothing.

## Design
- The API, additions only: `codec`, `bitrate` (the average, in kbit/s), `sample_rate` and `bits` for an episode, wherever one is answered. `""` and 0 while they are not known.
- The publisher is never asked for this. It comes from the first bytes and the size, which the server sees before an episode plays, and from the whole file when that is here for the waveform.
- Told to everybody who follows the podcast once somebody listened to it for half a minute, or once its waveform was made. A play in private listening is remembered nowhere: only who plays it sees it, while it plays.
- The average leaves out the tag in front of the sound, often with a picture, and what is no sound in an MP4 (once the whole file was here). For MP3 and AAC the usual number is told when the average is within 3 % of it. By the feed's length at first, by the real one after the waveform.
- Rather nothing than something that is not so: an MP4 is AAC or ALAC only where it says so.
- Kept with the episode, and replaced when the publisher sends a file of another size.
- The page does not show it yet.

## Changes
- `server/episodeformat.py` (new): reads a few numbers at fixed places. No program is started for it.
- `server/podcasts.py`: six columns of `u.podcast_episodes`, added at the first start; an older version runs on with them.
- `server/podcastrelay.py`, `server/episodewave.py`, `server/player.py`: what they saw, and when it may be remembered.

## Verification
- `tests/test_episodeformat.py`: files of each kind made with ffmpeg, a tag longer than the first bytes, files that are anything, a length that is wrong, another file meanwhile, private listening, data of before.
- 26.41.0, this code and 26.41.0 again on one invented library: nothing lost.

## Files modified
- `server/`: `episodeformat.py` (new), `podcasts.py`, `podcastrelay.py`, `episodewave.py`, `player.py`
- `shared/README.md`, `shared/api.json`, `shared/examples/`, `demo/fake-api.js`, `CLAUDE.md`, tests
