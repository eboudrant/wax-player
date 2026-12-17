# feat: searching an artist's name shows their albums first, then their tracks

## Intent
Prompts summary:
- "if I search for [an artist] in albums it shows no album, just tracks, since [they are] an artist it should show album from the
  artists. Track from [the artist] should also take priority".
- "weird, it said 'No album matches.'", "I had [a] tag selected ... no track should have been shown then?"

The album was found, but the tracks always came above it: with six tracks shown, the albums started under the player bar. Among the
tracks, a title counts more than an artist, so songs that mention a name came before the songs of that artist.

"No album matches." came beside 17 tracks because a tag button was on: it limited the albums, not the tracks, and nothing said so.

## Design
- **The text names an artist** when it is the name or its beginning, without accents, case or a leading "The". The albums then come
  above the tracks: first those of the artist, then those that only mention the name (title, folder, tag).
- A long list of albums shows one row (two on a phone, a tablet or the wall of covers) and "Show all N albums", so that the tracks stay in reach.
- **Tracks**: when the text is the whole name of an artist, with or without a guest ("feat."), the tracks of that artist come first,
  then the rest of the albums of that artist, then the tracks that mention the name. Only the whole name does this: for "love",
  songs called Love still come before the songs of a band whose name begins with it.
- Any other text: as before, tracks above, albums below.
- **The search stays within the Liked and tag buttons that are on**, tracks as well as albums. With no album there, the page says where
  it looked, how many albums match in the whole library, and offers to search it (that turns the buttons off).
- The album filter reads the words of the text as the track search does: punctuation does not count. It also ignores accents, as the track search already did ("etoile" finds
  "Étoile").

## Changes
- `server/database.py`: `_artists_called`, the order of `search_tracks`, and its `tag` and `liked`; `GET /api/search?tag=&liked=1`.
- `static/js/library.js`: `foldText`, `searchWords`, `namesArtist`, `_placeAlbums`, `_noAlbumHtml`, `_chipsChanged`; `browse.js`, `search.js`, `index.html`, `styles.css`.
- `demo/fake-api.js`: the same order.

## Verification
- `tests/test_search.py`: whole names, guests, accents, "The", other words as before; it fails on the old code.
- Page tests, desktop and phone: albums above for an artist, tracks above for a title, the first rows and "Show all", a search
  within a tag and out of it, punctuation and accents.
- On a copy of a real library (about 16,300 tracks): a search takes 0 to 19 ms.
- Full Python, page and demo test suites.

## Files modified
- `server/database.py`, `server/handler.py`, `static/index.html`, `static/styles.css`, `static/js/library.js`, `static/js/browse.js`,
  `static/js/search.js`, `demo/fake-api.js`, `README.md`, `tests/test_search.py`, `tests/screenshots/views.spec.js` and two pictures.
