# A playlist for each decade, with one click

## Intent
The owner: "auto create playlist option, ex by decade", kept "up to date", then decades only, with a click that starts the music.

## Design
- The Playlists tab begins with a row "Decades": a tile for each decade with 10 tracks at least, all before 1950 in one.
- A click plays it, shuffled; while it plays, a click pauses. The name opens its page: shuffle, play by year, add to the queue, the tracks by year.
- It follows the library by itself: what is in it is read from the library when it is asked for. Nothing in it can be added, moved or taken out.
- Playing one makes its playlist, once, also after two clicks at the same moment. In the web app it stands only in this row. Deleted elsewhere, its tile stays and the next click makes it again.
- While a person is incognito it plays all the same, and no playlist is made.
- Its page has the first 5,000 tracks at most, and says how many there are; playing takes all.
- No new table and no new field: the mark is the playlist's id, `decade-1990-` and the profile's.
- A tile says "90s" in a dashed frame until its picture is there: `static/decades/<decade>.jpg`, any of them first.

## Changes
- Kotlin server only: `decades.kt`, `GET /api/decades`, `decades` in `/api/hello` (`server-kotlin/shared/decades.md`, `cases/decades.json`).
- `static/js/decades.js`, and `playlists.js` for its page. The demo has it too.
- An episode's line and a bookmark's in the drawer show the focus of the keyboard again, as a tile does.

## Verification
- `test_decades.kt`, compiled and run by GitHub only. `tests/decades.test.js`, `tests/demo.test.js`, a page test on a phone's and a desktop's size.
- Not tested: a real phone, a screen reader, the time a very large decade takes.

## Files modified
- `server-kotlin/`, `static/js/`, `static/styles.css`, `static/texts/en.js`, `static/index.html`, `demo/fake-api.js`, tests
