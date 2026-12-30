# fix: a folder that was searched for is not empty, and capital letters make no difference

**Date:** 2026-12-30
**Type:** fix

## Intent
Prompts summary: a folder found by typing a word in Folders says "2 albums" and then "No album matches"; and look whether capital letters matter
anywhere in the search and where names are compared.

## Design
- The word stays in the search box when a folder is opened. The albums there were compared by everything about them, also their folders, but the
  folders inside by their own name only ("LP1"), so they went away. A folder now also stays when an album in it has the words.
- Capital letters: the search of albums, tracks, folders, playlists and settings did not look at them already, nor the pages of artists and genres.
  These did:
  - Statistics: an artist or a genre written in two ways was counted twice and listed twice. Now once, called as most of it is written.
  - The tracks of an album repeated its artist when they wrote the name with other capitals, and "VARIOUS ARTISTS" counted as an artist.
  - A tag typed as "Late Night" on one album and "late night" on another made two tags. A tag typed now takes the spelling the other albums have.
    What is there stays as it is, also what a client tells later.

## Changes
- `static/js/browse.js`, `static/js/library.js` (`albumHas`), `static/js/album.js`
- `server/database.py` (`one_case`, `one_spelling`), `server/userdata.py`, `server/listenstats.py`, `server/libstats.py`; the demo's pretend server the same

## Verification
- Each with a test that failed before: a page test for the folder, `tests/test_one_case.py`, `tests/test_listenstats.py`, `tests/one-case.test.js`
- The search of tracks tried with every letter that has two cases: the Latin, Greek and Cyrillic letters in daily use are found in either

## Files modified
- `static/js/browse.js`, `static/js/library.js`, `static/js/album.js`, `server/database.py`, `server/userdata.py`, `server/listenstats.py`, `server/libstats.py`,
  `demo/fake-api.js`, `tests/screenshots/views.spec.js`, `tests/test_one_case.py`, `tests/test_listenstats.py`, `tests/test_outbox.py`, `tests/one-case.test.js`
