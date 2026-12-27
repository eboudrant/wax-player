# Playlists: the server plays them

## Intent
The server keeps playlists. Now it plays one, shuffled or not, from any of its lines, and adds one to the queue. The pretend server of the demo and of the page tests has them too. Nothing of
it is on the page yet.
**Prompts summary:** play a playlist, shuffle it, add it to the queue.

## Design
- **One playlist is named in the request**, not its tracks: `{"playlist": id}` in `play` and `queue/add`. The server reads it at that moment, so a page with an old view never plays an old one.
- **From a line, by its number**, not its place: a track that is in it twice starts at the right one. A line that is not there any more is refused, rather than another song played.
- **A track whose file is gone is left out.** Asked to start at one, the next that is there starts.
- **Shuffle** switches the device's Shuffle on and starts anywhere. Switched off later, the playlist's own order comes back. When the device refuses, Shuffle is as it was before.
- **What plays is a copy.** A playlist changed later changes no queue, as with an album.
- Somebody else's playlist, a deleted one and one that never was get the same answer.
- `shared/cases/playlists.json` says what each change makes of a playlist, line by line. The server and the pretend one are both tested with it.

To come: the page, the port for outside, and the name in `can` of `/api/hello` once all of it is there.

## Changes
- `server/playlists.py`: `to_play`; `server/player.py`: `play_tracks` may start shuffled; `server/handler.py`: `play` and `queue/add` take a playlist.
- `demo/fake-api.js`, `demo/fake-data.js`: playlists, with invented music.
- `shared/`: the shapes, examples and rules.

## Verification
- Tests of what goes in the queue, of the start when shuffled, of a device that refuses, of somebody else's playlist, and the 25 steps of the rules on both servers.
- All the Python and JavaScript tests.
- Not tried on a real device.

## Files modified
- `server/handler.py`, `server/player.py`, `server/playlists.py`, `demo/fake-api.js`, `demo/fake-data.js`
- `shared/README.md`, `shared/api.json`, `shared/cases/playlists.json` (new), `shared/examples/playlist*.json` (new)
- `tests/demo.test.js`, `tests/shared.test.js`, `tests/test_player_logic.py`, `tests/test_playlists.py`, `tests/test_shared.py`
