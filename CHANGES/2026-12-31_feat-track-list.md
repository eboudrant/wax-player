# The list of tracks: even lines, and a speaker that moves with the music

**Date:** 2026-12-31
**Type:** feat

## Intent
Prompts summary: remove the gray ground of the playing track, animate its icon with the music, remove "Show all", make all lines equally high with two lines of title
at most, and set time, heart and menu equally far apart.

## Design
- Every line of an album is 56 px high (more with a larger text), one or two lines of title. A longer title is cut; the whole one stands at the top of the line's menu, which scrolls when it is very long.
- The playing line has no ground: a bold title, and a speaker in place of its number. In a playlist and in Up next the speaker is on the cover.
- The speaker's three waves follow the loudness of the music, measured against the five seconds before and after, so a beat is seen in a quiet part too. Still while paused, without levels, and where the device asks for less movement.
- The gaps are measured between what is seen, 16 px each. The heart and the menu can be tapped over the whole height of the line.
- No line between two tracks. A playlist has the album's order: title, time, heart, then the cross. With the keyboard the ring goes round the icon, not over its neighbour.
- With a mouse the three buttons of a line stay, and the whole title is a hint. The number of plays stays there; on a phone it is in the menu.

## What it asks of the server
Nothing new: the answer that the VU meters have (`/api/tracks/<id>/meters`), once for a track, shared by the meters and the speaker, and kept by the server as before.
It is asked for only while a playing line is on the screen with nothing over it, the page is looked at, music plays and has played for three seconds. An open page alone asks for none.

## Changes
- `static/js/sound-levels.js`: the levels of the track that plays (moved here from `nowplaying.js`) and `PlayingIcon`.
- `static/js/album.js`, `playlists.js`, `player.js`, `popmenu.js` (a title over a menu), `static/styles.css`. `TrackTitles` is gone.
- `shared/cases/playing-icon.json`: how the waves follow the levels, a rule of every client.

## Verification
- `tests/sound-levels.test.js`; page tests: the height, the gaps, the menu, the waves, one request for a track, and none in five cases where nobody sees them.

## Files modified
- `static/js/sound-levels.js`, `static/js/album.js`, `static/js/discs.js`, `static/js/longtitles.js`, `static/js/nowplaying.js`, `static/js/player.js`, `static/js/playlists.js`, `static/js/popmenu.js`,
  `static/index.html`, `static/styles.css`, `static/lab/components.html`, `static/lab/themes.html`, `shared/cases/playing-icon.json`, `shared/README.md`, `tests/sound-levels.test.js`, `tests/player-bar.test.js`, `tests/screenshots/views.spec.js`, `CLAUDE.md`
