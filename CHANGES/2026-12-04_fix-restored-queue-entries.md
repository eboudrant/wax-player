# Keep the playing track after a server restart

## Intent
Found while restarting the local server for the owner ("Restart when paused"): the Evo kept playing the album, but
after the restart wax-player showed it as "Playing from another source" and lost its track, time and waveform.

## Design
- Queue entries have ids carried in the media URLs (`?e=<entry>`). The queue saved across restarts only kept the
  track paths, so a restored queue got new ids and the URL the renderer was still playing matched nothing. Worse, a
  new id could match a different entry by chance.
- `data/queue.json` now also keeps the entry ids; a restored queue reuses them, and new entries get ids above them.
- A media URL is only matched to an entry when the track id in the URL matches too. When the entry id is unknown
  (queue files written before this change), the current entry still matches if it is the same track.

- Found by CI on this PR: a poll that asked the renderer just before a track change could apply its stale answer
  afterwards and jump back to the previous track (a flaky test, and a possible flicker after a skip). A poll begun
  before a track start is now dropped. Test players no longer run their own poll thread unless the test needs it.

## Changes
- `server/player.py`: entry ids saved and restored, id counter above restored ids, safer `_queue_pos`, stale polls
  dropped, `Player(poll=False)` for tests.

## Verification
- `tests/test_player_logic.py`: a restart while the renderer plays keeps the track (same ids, new ids higher, not
  external), and a queue file without ids still recognizes the playing track but not another track of the queue.
- All Python tests pass.

## Files modified
- `server/player.py`, `tests/test_player_logic.py`, `CHANGES/2026-12-04_fix-restored-queue-entries.md`
