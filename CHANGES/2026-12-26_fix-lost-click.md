# A click on Play or Pause is never lost

## Intent
Now and then a click on Play or Pause did nothing.
**Prompts summary:** review the code for faults and slow places, prove each one with a test or a figure, and fix it. Nothing that changes how it looks or works.

## Design
While music plays the page hears from the server each second, and drew the icon of the Play button again each time, the same one. When that fell between the press and
the release of the mouse, the two were on different icons, and the browser made no click of them. The icon is drawn only when it changes, as the heart beside it was already.

Everything else that the player's state draws was looked at too, by giving it the same state twice: only texts are written again, which loses no click.
"Search again" in the choice of a device had the same fault, every 4 seconds while it is open.

## Changes
- `static/js/player.js`: `playIcon`, for the bar; `_refreshRendererList`. `static/js/nowplaying.js`: the same for the Now Playing screen.

## Verification
- A page test for each of the two buttons: the mouse goes down, the state comes, the mouse goes up, and the pause is sent. The same for "Search again". All three fail with the code of before.
- All the page tests, with the pictures of before.

## Files modified
- `static/js/player.js`, `static/js/nowplaying.js`
- `tests/screenshots/views.spec.js`
