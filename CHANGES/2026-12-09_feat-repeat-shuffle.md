# feat: repeat and shuffle; the end of the queue stops (the Evo no longer starts an album over)

## Intent
An album played to its end started again: the music must stop unless repeat is on. And repeat and shuffle, as on any
music player.

Prompts summary:
- "when I play an album and it finishes does it repeat? that's a bug, it needs to stop unless I explicitly set repeat,
  btw we need repeat and random, same feature as a music player"

## Design
- The history showed it: after "End Of Summer" (track 12 of Deadbeat) the Evo played "No Reply" (track 2), and
  wax-player followed. The Evo's own queue (StreamMagic, read only: `queue/list`) held the twelve tracks, then a second
  "No Reply" and later two "Loser": the Evo adds every SetNextAVTransportURI to its queue instead of replacing the next
  track, and wax-player had sent some twice (a double start; server restarts, after which it did not know it had sent
  it). After the album, the Evo played its leftover.
- No duplicates: before sending a next track, wax-player asks the renderer what it has next (GetMediaInfo NextURI, which
  the Evo gives) and does not send the same one again.
- The end decides: when a track ended and the renderer went on with something our queue did not put next, our queue
  decides: the next of ours, or at its end the renderer is stopped (the last track stays the current one). The
  renderer's own Next and Previous mid-track are still followed.
- Repeat (off, all, one): one place says what plays next (`_next_pos`): the next, the first again (all, chained gapless),
  the same one (one: not chained, the end-of-track fallback starts it again). Next at the end wraps when repeat is on.
  Levelling between albums follows the real next track.
- Shuffle: on, the tracks after the current one in a random order (the one playing goes on; an album started with it
  on begins with the track chosen); off, the queue back in its order from where it is (tracks added meanwhile keep their
  place: after the current one, or at the end). Up next shows the order that plays.
- Per device, kept with its queue (the queue file: `repeat`, `shuffle`, `original`), and moved with it to another device.
- Buttons: on the player bar (from a tablet's width) and on the Now Playing screen beside the big buttons: shuffle,
  previous, play, next, repeat; lit with a dot when on, repeat one as a "1".

## Changes
- `server/player.py`: `REPEAT_MODES`, `repeat`, `shuffle`, `_original`; `_next_pos`, `_renderer_next`, `set_repeat`,
  `set_shuffle`, `dev_stop`; `_queue_next`, `next`, the poll and the end-of-track fallback use `_next_pos`; saved and
  handed over with the queue; `state()` gives `repeat` and `shuffle`.
- `server/handler.py`: `POST /api/player/repeat {mode}`, `/shuffle {on}`.
- `static/index.html`, `static/js/player.js` (`showPlayModes`, `cycleRepeat`, `toggleShuffle`), `static/js/nowplaying.js`,
  `static/styles.css`: the buttons.
- `demo/fake-api.js`, `demo/fake-data.js`: repeat and shuffle in the fake player. `README.md`.
- Tests: `tests/test_player_logic.py` (a renderer that queues like the Evo), `tests/demo.test.js`,
  `tests/screenshots/views.spec.js`; screenshots with the two buttons.

## Verification
- `test_the_end_of_the_album_stops_whatever_the_renderer_kept`: a restart does not send the next track twice (fails on
  the code before this change), a leftover after the last track is stopped. Repeat all wraps gaplessly, Next at the end
  wraps; repeat one replays without chaining; shuffle keeps the track playing and puts the order back (a track added
  meanwhile after the current one); shuffle on when an album starts; both kept across a restart.
- Demo API test: the end stops, repeat all and one, shuffle and back, an unknown mode refused.
- Screenshot test: the buttons send repeat all, one, off and shuffle, lit when on; `transport-repeat-shuffle.png`.
- `python -m unittest discover -s tests`, ruff, bandit, `node --test`, the whole screenshot suite: pass.

## Files modified
- `server/player.py`, `server/handler.py`
- `static/index.html`, `static/js/player.js`, `static/js/nowplaying.js`, `static/styles.css`
- `demo/fake-api.js`, `demo/fake-data.js`, `README.md`
- `tests/test_player_logic.py`, `tests/demo.test.js`, `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/*.png`
- `CHANGES/2026-12-09_feat-repeat-shuffle.md`
