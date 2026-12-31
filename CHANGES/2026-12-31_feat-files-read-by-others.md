# Music files read without ffmpeg

## Intent
Prompts summary: a Python program that runs the server inside itself, where no other program can be started, should be able to read a music folder too:
the tags in Python, sound and pictures by a decoder that it gives.

## Design
- `media.by(own)`, said once before the start: how long a file is where it does not say so, its sound in one pass (the outline, the levels and the
  loudness, in decibels), a picture as a JPEG, and its pixels. What becomes of the values is decided where it was. Nothing in the server uses it.
- `server/tagread.py` reads the tags of FLAC, MP3, M4A, WAV and AIFF, in the shape that ffprobe gives. Such a file may come from anybody: each size that
  it names is looked at before that much is read, and there is an end to the bytes, the pieces and the time of one file. The picture inside is handed on
  as it is. Whatever is wrong with a file ends in "nothing".
- For the words alone a FLAC's picture is jumped over. Of a decoder's answers those of four tracks are kept, half an hour of sound at most.
- M4A files are only taken where the decoder says that it plays what is in them. A server with ffmpeg leaves them out, as before. A kind
  that the decoder does not play counts as left out, not as damaged.
- Episodes get no outline there, as that needs ffmpeg.

## Changes
- `server/media.py`, `server/start.py`, new `server/tagread.py`.

## Verification
- `tests/test_tagread.py`: the same words and pictures as ffprobe finds on nine kinds of files, on tags of every age (ID3 2.2 to 2.4, version 1, written as old
  programs did) and on the less usual (AIFC, WAV of more than 4 GB, six channels, names said twice); a thousand files broken by chance; sizes that are only
  said, pieces without end, a file with a hole, a tag written to be searched for a minute.
- `tests/test_media.py`, `tests/test_start.py`: one pass for all three; whatever the decoder raises or says, and that a failed pass is
  asked for again; a folder scanned, with outline and levels, in a
  Python that starts no program.

## Files modified
`server/tagread.py`, `server/media.py`, `server/start.py`, `server/scanner.py`, `server/episodewave.py`, `server/episodeahead.py`, `server/handler.py`, `server/player.py`, `CLAUDE.md`,
`tests/test_tagread.py`, `tests/test_media.py`, `tests/test_start.py`
