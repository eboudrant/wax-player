# What the file of an episode is

## Intent
Prompts summary: "could we have the audio quality", "on podcast". A track says "FLAC 24/96"; an episode said nothing.

## Design
- The API, additions only: `codec`, `bitrate` (the average, in kbit/s), `sample_rate` and `bits` for an episode, wherever one is answered. `""` and 0 while they are not known.
- The publisher is never asked for this. It comes from the first bytes and the size, which the server sees before an episode plays, and again from the whole file when that is here for the waveform.
- For MP3 and AAC the usual number is told when the average is within 3 % of it: a picture in the file moves it a little.
- Kept with the episode, and replaced when the publisher sends a file of another size.
- The page does not show it yet.

## Changes
- `server/episodeformat.py` (new): reads a few numbers at fixed places. No program is started for it.
- `server/podcasts.py`: five columns of `u.podcast_episodes`, added at the first start; an older version runs on with them.
- `server/podcastrelay.py`, `server/episodewave.py`: tell what they saw.

## Verification
- `tests/test_episodeformat.py`: files of each kind made with ffmpeg, a tag longer than the first bytes, files that are anything, a length that is wrong, another file, a full disk, data of before.

## Files modified
- `server/`: `episodeformat.py` (new), `podcasts.py`, `podcastrelay.py`, `episodewave.py`
- `shared/README.md`, `shared/api.json`, `shared/examples/`, `demo/fake-api.js`, `CLAUDE.md`, tests
