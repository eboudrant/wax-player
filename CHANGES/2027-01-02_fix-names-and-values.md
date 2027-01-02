# Names a screen reader can say

## Intent
Who hears the web app knows which heart it is, what the main button will do, where the music is, and which page is open.

Prompts summary: the first corrections for accessibility, errors and names.

## Changes
- Each heart is "Like" and the title of its track, album or episode. The name stays when it is pressed.
- The main button of the bar and of Now Playing is "Play" or "Pause", by what it will do.
- The large seek bar says "1:23 of 3:41", no longer a number of seconds.
- Each page has a title in the browser's tab: "Stats · Wax Player", an album's, a playlist's or a podcast's name, a page of the settings.

## Verification
- `tests/screenshots/names.spec.js` looks at each of the four, on a phone and a desktop.

## Files modified
- `static/js/pagetitle.js` (new), `album.js`, `browse.js`, `search.js`, `playlists.js`, `podcasts.js`, `player.js`, `nowplaying.js`, `router.js`, `settings.js`; `static/index.html`
- `tests/screenshots/names.spec.js`, `tests/screenshots/views.spec.js`
