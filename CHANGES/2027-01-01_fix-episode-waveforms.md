# The waveform of an .m4a episode grows too, and one that broke off goes on

## Intent
Prompts summary: "I started a podcast on nas and so far no waveform arriving". Two reasons: the podcast's files are .m4a, which were only read once whole, and the
publisher's line broke in the middle, after which an hour was waited.

## Design
- An MP4 with its index in front, as those made to be played from a line have it, is read while it comes, like an MP3. One with its index at the end comes in one go, as before.
- A line that breaks is taken up where it broke, after 2, 5, 15, 30 and 60 seconds; the count begins anew once 16 MB more came. Only when the publisher names the version that it
  sends (`If-Range`), so never a piece of another file. No byte is fetched twice.
- All of a file has an hour, with its breaks: one that crawls does not hold the place of the others.

## Changes
- `episodewave._index_first`, `_fetch`, `GO_ON`.

## Verification
- `tests/test_episodewave.py`: the growing part with an MP4 too; where its index stands, in nine shapes; a line that breaks once, twice and for ever, without a version, with another
  file behind it, and a stop in a pause.
- The first 8 MB of a real .m4a episode of 227 MB, handed on as they came: 95 seconds of its waveform after 4 MB, 260 at the end.

## Files modified
`server/episodewave.py`, `tests/test_episodewave.py`
