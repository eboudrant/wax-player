# The bar goes back when a song starts again

## Intent
A song played in the browser, and Play was pressed on it once more. The music began again, but the bar and the time stayed where they were until the music got there.
**Prompts summary:** found while the playlists were tried by hand before the release.

## Design
The bar never goes back by a little: it stands still until the clock is there. When the music plays in this page, the page's own clock is already at the start when the server's
answer comes, so the two agreed, and the bar waited for a place half a minute away. Now it waits for less than two seconds only, as it was meant.
A player on the network was not affected.

## Changes
- `static/js/player.js`: `_anchorTo`

## Verification
- `tests/shared.test.js`: a song starts again at 31 seconds. Without the correction it fails. The cases of `shared/cases/position.json` pass as before.
- In a real browser, with an invented library: Play twice on a playlist.

## Files modified
- `static/js/player.js`, `tests/shared.test.js`
