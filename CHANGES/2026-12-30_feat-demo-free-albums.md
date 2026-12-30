# feat: the demo plays music

**Date:** 2026-12-30
**Type:** feat

## Intent
Prompts summary: the demo in the browser showed about 400 well-known albums without a sound. It should have the project's free recordings, with covers drawn for
it, and play them; and the README's pictures should show the same.

## Design
- 60 albums: three real recordings that their artists let others use (CC BY 4.0), twenty times each, with a number after the name, so that there is something to
  scroll. Each has a cover of its own, drawn by a few lines of code. An album's page says whose music it is, by what licence, where the artist's page is, and that it
  is the same album again. The strip at the top names the artists too.
- The music plays in the visitor's browser, through the page's own player for that. Nothing of it is fetched before somebody presses Play.
- The seek bar and the meters show the real recordings: their outlines and levels are made beforehand by the server's own code.
- The other devices stay pretend: they move a clock, without sound. The invented podcasts have no recordings: they play on those devices only, and the page says so.
- Nothing is asked of the Cover Art Archive or MusicBrainz any more.
- The files under `demo/demo-music/` are the same, at the same addresses.
- The demo begins in the theme Wax, as a new installation does, light or dark after the visitor's own setting. Who chose another theme before keeps it.
- The README's pictures are files of their own, so the page tests' pictures stay as they are.

## Changes
- `demo/demo-albums.js` (new): the albums, their covers, their words, the playlist "Demo mix"
- `demo/demo-levels.js` (new, made by `tools/build_demo_levels.py`): lengths, outlines and levels
- `demo/demo-data.js`, `demo/sw.js`, `demo/banner.js`, `demo/build.py`, `demo/index.html`: the new collection, covers, music
- `demo/fake-api.js`: this browser as a player, only with data that has music
- `static/js/album.js`: the line under an album's text can name its own source (`info.source`, sent by the demo only)
- `tools/readme_pictures.js` (new), `docs/pictures/` (new): the README's pictures, taken from the demo
- Gone: `demo/catalog.js`, `demo/albums.txt`, `tools/build_demo_catalog.py`, `tests/test_demo_catalog.py`

## Verification
- `tests/demo.test.js`: the albums against the list of the music, the credits, playing on by itself, commands, a click that the browser waits for, a closed page and its place, moving to
  another device and back, a worker that starts again
- The built site in Chrome, without sound: nothing fetched at opening, then playing, a jump, a pause, the next track by itself, a reload, no error
- Not tried: Safari, Firefox, a phone

## Files modified
- As above, with `README.md`, `docs/development.md`, `CLAUDE.md`, `tests/demo.test.js`, `tests/test_demo_build.py`
