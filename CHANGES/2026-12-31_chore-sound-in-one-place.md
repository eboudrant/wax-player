# One place that looks inside files

## Intent
Prompts summary: one place for the work of ffmpeg, so that the rules know no program. Nothing may change for a server: the same numbers for
waveform, meters and loudness.

## Design
- `server/media.py` answers six questions with plain values: what a file says of itself, the picture in it, a picture's pixels, the loudness of equal
  parts, the levels of both sides 20 times a second, and the loudness of all of it. Nothing or None when it cannot be had.
- What the values become (heights, bytes, a colour, a gain) stays where it was.
- Left where they are: an episode's outline, a track as MP3 and copies in a smaller format, as these talk with ffmpeg while it works.

## Changes
- New `server/media.py`; `tags.py`, `art.py`, `covercolors.py`, `waveform.py`, `meters.py`, `loudness.py` and `scanner.py` ask it.

## Verification
- The version before and this one on ten files (FLAC in 16 and 24 bits, 96 kHz, MP3 with one channel, MP3 with a picture, WAV, AIFF, M4A, silence, a broken one
  and a picture): the very same commands and the very same answers.
- `tests/test_media.py`: the commands word for word, what comes when a program is not there, fails, hangs or says something odd, and that nobody else starts one.

## Files modified
`server/media.py`, `server/tags.py`, `server/art.py`, `server/covercolors.py`, `server/waveform.py`, `server/meters.py`, `server/loudness.py`,
`server/scanner.py`, `CLAUDE.md`, `tests/test_media.py`, `tests/test_meters.py`, `tests/test_waveform.py`, `tests/test_levelling.py`,
`tests/test_podcast_pictures.py`, `tests/test_new_music.py`, `tests/test_spelling.py`
