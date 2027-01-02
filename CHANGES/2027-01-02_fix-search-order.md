# A search for an album finds the album first, and its songs in order

## Intent
A user's report, passed on by the owner: a search for an album's name shows all its songs first, in no order, and the album below them.

## Design
- The albums stand above the songs when the text names an artist or an album: each word is in the title, or a word of it begins so ("long way" for "The Long Way Round"). Only the first rows, as for an artist, so a song with that very title is still near.
- Found by something else (the folder, the genre, a tag, the format): the songs first, as before.
- An album whose title has the words: its songs stand together, by disc and number. Songs of other albums with the words in their title come before them, as the best match.
- An artist's own songs still come before all others when the text is the artist's name.

## Changes
- `search_tracks` in both servers, `albumNamed` in `static/js/library.js`, the demo.
- `shared/cases/wall.json`: four cases more, and `above`, whether the albums stand above the songs.

## Verification
- `tests/test_search.py` and its Kotlin twin, `tests/shared.test.js`, the page tests of the search.
- 156,000 made-up songs on a Mac, Python: "love" 50 ms before, 63 ms now; "paper moon" 17 and 19 ms.

## Files modified
- `server/database.py`, `server-kotlin/.../database.kt`, `static/js/library.js`, `static/js/search.js`, `demo/fake-api.js`, `shared/cases/wall.json`, tests
