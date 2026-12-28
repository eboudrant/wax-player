# Search: a name with its accents written apart

## Intent
**Prompts summary:** read the server's code for faults, each with a test, and correct the small ones. This one is from the search for tracks.

## Design
- An "é" can be written as one sign, or as an "e" and an accent of its own. They look the same. A Mac writes file names the second way, so a name copied from there and pasted into the search has its accents apart.
- The search for tracks took such an accent for the end of a word: "Étoile" became "e" and "toile", and nothing was found, while the albums on the wall were. Now both ways of writing find the same.
- Some letters have no sign of their own with that accent, and the small letter of the Turkish "İ" is one of them: "İstanbul" found nothing, even written as in the title. Such an accent no longer ends the word.
- A title can be kept with its signs apart too, as its tag has it: each word is asked for in both ways.

## Changes
- `server/database.py`: `_fts_query` (the search, and the list of all tracks)

## Verification
- `tests/test_search.py`: the same name both ways, in the search and in the list; "İstanbul"; a title kept apart. They fail on the code before.

## Files modified
- `server/database.py`, `tests/test_search.py`
