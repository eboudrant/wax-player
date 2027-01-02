# A search for an album finds the album first, and its songs in order

## Intent
A user's report, passed on by the owner: a search for an album's name shows all its songs first, in no order, and the album below them.

## Design
- The albums stand above the songs when the text names an artist or an album: each word is in the title, or a word of it begins so ("long way" for "The Long Way Round"). Only the first rows, as for an artist, so a song with that very title is still near.
- Found by something else (the folder, the genre, a tag, the format): the songs first, as before.
- The songs, in this order: of an album that is called so, all together by disc and number; songs that are called so; others with the words in their title; those of an album with the words in its title, together; the rest.
- An artist's own songs still come before all others when the text is the artist's name.
- "Show all ... albums" gives the focus to the first album that was not there before.

## Changes
- `search_tracks` in both servers, `albumNamed` in `static/js/library.js`, the demo. A word typed twice, or begun twice, is looked for once.
- `shared/cases/search.json`: the order of the songs, run by both servers. `shared/cases/wall.json`: four cases more, and `above`, whether the albums stand above the songs.

## Verification
- `tests/test_search.py` and its Kotlin twin, `tests/shared.test.js`, the page tests of the search.
- 156,000 made-up songs on a Mac, Python: "love" 43 ms before, 67 ms now; "paper moon" 13 and 20 ms; a letter that begins most titles 0.5 and 0.7 s; the same letter eight times 3.2 and 0.7 s.

## Files modified
- `server/database.py`, `server-kotlin/.../database.kt`, `static/js/library.js`, `static/js/search.js`, `demo/fake-api.js`, `shared/cases/`, tests
