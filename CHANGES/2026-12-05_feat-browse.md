# Browse the library by genre, tag, folder, or as a sortable track list

## Intent

Prompt summary: "a way to browse albums by genre, by tag, by directory; see all tracks and be able to sort them by date, length, etc."

## Design

- The library gets tabs above the search box: Albums, Genres, Tags, Folders, Tracks. Each place has its own address
  (`#library/genres/<genre>`, `#library/tags/<tag>`, `#library/folders/<path>`, `#library/tracks`), so the browser's
  Back, reloads and bookmarks work, and the library keeps one scroll position per place (Back from an album lands
  where you were in that genre or folder).
- Genres, tags and folders are built in the browser from the album list it already has: no new server call.
  Genres are split on commas, semicolons and slashes and merged whatever the case, as in the library statistics
  ("Pop, Rock" counts for both). Albums without a genre tag are under "No genre".
- Folders follow the music folders: sub-folders as cards with a cover mosaic, then the albums right there. A folder
  holding exactly one album shows as that album.
- A genre, tag or folder page shows its albums with the usual sort, search and grid/wall toggle; the arrows on an
  album page go through that place's albums.
- Tracks: the whole library (16k tracks) is sorted on the server and loaded 200 at a time while scrolling
  (`GET /api/tracks?sort=&desc=1&q=&offset=&limit=`). Sorts: artist, title, album, year, length, date added (file
  date), most played, last played, quality. Click a column header (desktop) or use the sort menu and the direction
  button (phone). Tracks without the value sorted on come last either way. The search box searches tracks (FTS).
  A click plays the list in its order from that track (up to 500 tracks); hover shows like, play next, add to queue.

## Changes

- `server/database.py`: `list_tracks()` and `TRACK_SORTS` (whitelisted ORDER BY expressions).
- `server/handler.py`: `GET /api/tracks`.
- `static/js/browse.js` (new): tabs, genre / tag / folder pages, the track list.
- `static/js/library.js`: album filter and render follow the current place; the Liked and tag chips stay on the Albums tab.
- `static/js/router.js`: `#library/<mode>/<value>` routes, scroll position per place.
- `static/index.html`, `static/styles.css`: tabs, sort direction button, cards, track list columns (fewer on narrow
  screens and when the queue drawer is open).

## Verification

- `tests/test_userdata.py` `test_7_track_list`: sort, direction, paging, plays order, search, unknown sort.
- Screenshot tests: new "Browse" group (genres, tags, folders, track list sorted by length and reversed); library
  baselines regenerated for the tabs. 59 pass.
- Checked against a copy of the real library on a second local server (port 8790): genres, tags, folders (Back
  restores the folder and scroll position), track list sorted by length with infinite scroll, phone layout.
- `ruff format`, `ruff check`, unittest (105), bandit.

## Files modified

- `server/database.py`, `server/handler.py`
- `static/index.html`, `static/styles.css`, `static/js/browse.js`, `static/js/library.js`, `static/js/router.js`
- `tests/test_userdata.py`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, screenshot baselines
