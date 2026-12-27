# The bar goes back when a song starts again

## Intent
A song played in the browser, and Play was pressed on it once more. The music began again, but the bar and the time stayed where they were until the music got there.
**Prompts summary:** found while the playlists were tried by hand before the release.

## Design
The bar never goes back by a little: it stands still until the clock is there. When the music plays in this page, the page's own clock is already at the start when the server's
answer comes, so the two agreed, and the bar waited for a place half a minute away. Now it waits for less than two seconds only.

For that the page's own clock has to be right. When a track broke off and its file is loaded again, the clock said 0 until the file was there. Now the page says the place where the track goes on, to the bar and to the
server. A place that was still to be set no longer reaches the next track, when that one is chosen meanwhile, and a
connection that breaks once more before the file is there no longer sends the track back to its start.
A player on the network was not affected.

Two more things of the same place, seen by the second reader:
- Previous, more than three seconds into a track, means its start. In the browser nothing happened: a place of 0 was taken for "no place".
- That the server was away no longer counts as the one try that a file gets before it is skipped.

## Changes
- `static/js/player.js`: `_anchorTo`; `static/js/browser-player.js`: `place`, `startAt`, `onError`

## Verification
- `tests/shared.test.js`: a song starts again at 31 seconds. Without the correction it fails. The cases of `shared/cases/position.json` pass as before.
- `tests/browser-player.test.js`: a track that broke off, before its file is there again; the connection gone once more, another place, the start, or another track, in that moment.
- In a real browser, with an invented library: Play twice on a playlist.

## Files modified
- `static/js/player.js`, `static/js/browser-player.js`, `tests/shared.test.js`, `tests/browser-player.test.js`
