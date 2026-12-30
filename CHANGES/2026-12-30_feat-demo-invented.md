# The demo: an invented library, without sound

## Intent
The demo shows invented albums, artists and tracks, and plays nothing.

Prompts summary: invented names and no sound for the demo; its strip says so; the README's pictures follow.

## Design
- Sixty albums by twenty artists in `demo/demo-albums.js`, with 572 tracks, all invented. The covers are the ones drawn before.
- The devices are pretend and move a clock, so everything can be tried without a sound: queue, seeking, history, statistics. The part of the pretend server that let the
  visitor's browser play is gone.
- File formats are invented again too (FLAC, MP3, AIFF, WAV), so the statistics have something to show.
- Repairs made since stay: the first look is Wax, the queue of a first visit counts as a listen, a second Play changes nothing.
- The recordings in `demo/demo-music/` stay published as they are.
- Who visited before starts anew, in the theme they chose.

## Changes
- The demo's albums, strip, worker and pretend server; `demo/demo-levels.js` and `tools/build_demo_levels.py` are gone.
- `docs/pictures/` made again, the README's lines about the demo, its licence part, `docs/credits.md`, `docs/development.md`.

## Verification
- `node --test tests/*.test.js`, `python3 tools/run_tests.py demo`.
- The site built and opened on a computer's and a phone's size: an album plays on its pretend device, no fault, no music asked for.

## Files modified
- `demo/`, `docs/`, `README.md`, `CLAUDE.md`, `tests/demo.test.js`, `tests/test_demo_build.py`, `tools/build_demo_levels.py` (removed)
