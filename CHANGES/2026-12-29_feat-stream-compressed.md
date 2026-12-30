# Compressed music away from home: an experiment

**Date:** 2026-12-29
**Type:** feat

## Intent
Away from home a lossless track is a lot of data. The owner wants to try music that is made smaller as it plays, behind a switch, in a new
section of Settings for experiments.

### Prompts summary
1. Build smaller streaming away from home, with a switch in Settings, in a section "Experimental"; off by default.
2. Keep the format in one place that is easy to change.

## Design
- **Off by default.** `/api/hello` says `small_stream` only when it is on and ffmpeg has the encoder. Only an admin, at home, turns it on.
- **`GET /api/files/<id>.mp3?stream=1`** answers as a file: a length, a version, ranges. MP3 at a constant 256 kbit/s, because its size to the byte follows
  from the number of samples; the first frame tells the silence at both ends, so there is no gap between two tracks. All of the format is in
  `server/streamformat.py`.
- **A place that is not made yet is waited for**, six seconds at most, then the line is cut and the client asks again. The end goes out only when ffmpeg
  ended well, the size is the one that was said, and the music file is still the same.
- **Limits:** one at a time from outside and one at home; two for each person (for each device, where one was invited), what plays before any next track;
  nobody waits longer than 15 seconds behind somebody else's track, the client then plays the file itself; 30 begun in ten minutes; tracks up to
  half an hour; 500 MB of copies, and 500 MB stay free on the disk. ffmpeg runs with the lowest priority, reads one local file in the one format it
  is told, and is ended when it is too slow or nobody listens.
- What cannot be made is answered with 410: the client plays the file itself. Also when the disk is nearly full. Whoever goes on to another track does
  not wait for the one they left.
- **The web page uses it too**, opened from outside: the server says `compressed` in its answer to the page's sync, and only what the page's `<audio>` loads
  is another address. Whatever goes wrong with it, the original plays from the same place. At home nothing changes.

## Changes
- `server/streamed.py`, `server/streamformat.py`: new. `server/smaller.py` tidies these copies too.
- `server/handler.py`: the address and the setting; the rules for ranges and versions are one function for both kinds of file.
- Settings > Experimental, also in `/api/settings`, the demo and the examples.
- The image's test looks for the encoder.

## Verification
- `tests/test_streamed.py`: the size to the byte and the sound to the sample; a file that changes, cannot be read, or says a wrong length; no room; turns,
  shares and what the last run left. 359 random lengths were tried by hand as well.
- `tests/test_outside.py`: two people and one track, one of them taken off the list while it plays.
- A page test of the new section, with pictures.
- `tests/browser-player.test.js`: compressed, a refusal, a line that breaks. In Chromium: a track begins in 0.07 s, its length is right, and a place far
  ahead is found, also with a conversion slowed down to 12 times the speed of the music. In Safari's engine on a Mac, with the page itself: a line that is cut
  is no error there but the end of the track, so a compressed track that ends too early goes on as it is, from the same place. Not tried on a phone,
  nor in Firefox.
- Not tried: a real NAS, whose processor is slower.

## Files modified
`server/` (`streamed.py`, `streamformat.py`, `smaller.py`, `handler.py`, `hello.py`, `settingslist.py`, `settingslist.json`), `server.py`, `static/index.html`,
`static/js/settings.js`, `demo/fake-api.js`, `tools/fake_settings.js`, `shared/examples/settings.json`, `tests/`, `CLAUDE.md`
