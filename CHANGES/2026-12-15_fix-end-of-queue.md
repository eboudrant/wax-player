# fix: the end of an album leaves Up next empty; Play after it starts the album over

## Intent
An album played to its end on the Evo, with the Up next drawer open: the drawer listed the whole album again.

Prompts summary:
- "I was playing an album, it finished, and the playlist pane was open, the up-next is still filled with the album ?",
  then, after the cause and the fix were explained, "Yes, fix it".

## Design
When its last track ends, the Evo stops and points at the first track of its own queue. The first poll handled that
(the end of our queue: the last track stays the current one), but the next one saw another track of ours loaded and
followed it, as it does when the renderer goes on by itself. The current track became the first one, and the rest of
the album was "up next" again.

- A stopped renderer plays nothing, so the queue no longer follows it. It still follows one that plays or is paused on
  another of our tracks (gapless, the device's own Next button). A Stop on the device in the middle of an album now
  keeps the current track too, if the device points elsewhere.
- Play after the end used to start the album over only because of this bug; otherwise it would repeat the last track.
  The player now remembers that the queue ended (`Player.ended`, kept in the queue file and when the queue moves to
  another device): Play goes on with what was added since, or starts the queue from its first track.
- A renderer that stopped by itself at the end is no longer sent a Stop.

## Changes
- `server/player.py`: `ended`, `_end_of_queue`, the follow rule in `_poll`, `resume`.
- `demo/fake-api.js`: Play after the end does the same in the demo.
- `tests/test_player_logic.py`: a renderer that rewinds at the end (several polls), Play after the end, with a track
  added, across a restart, a stop in the middle.
- `tests/demo.test.js`: Play after the end.
- `tests/screenshots/mobile/now-playing-meters.png`: the picture of the mini player PR caught a needle in movement, so
  Screenshot Tests failed on `main`; the same new picture as in the Discogs PR.

## Verification
- The bug reproduced with the pretend renderer of the tests first: four of the new tests failed before the fix.
- `python -m unittest discover -s tests`, `node --test tests/demo.test.js tests/np-layout.test.js`, `ruff check .`,
  `ruff format --check .`, `bandit -r server/ -ll --skip B104`.
- Not tried on the Evo itself (nothing was sent to it).

## Files modified
- `server/player.py`
- `demo/fake-api.js`
- `tests/test_player_logic.py`
- `tests/demo.test.js`
- `tests/screenshots/mobile/now-playing-meters.png`
- `CHANGES/2026-12-15_fix-end-of-queue.md`
