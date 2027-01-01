# Covers are found more often, and only the right ones

## Intent
Prompts summary: for an album of a series, as "Office 97", the automatic search would have taken the cover of "Office 2007": nearly the same letters. And: "add Discogs" to that search.

## Design
- A cover that nobody looks at is only taken when its title has the very same numbers, however they are written: "Volume II" is "Vol. 2", "85-92" is
  "1985-1992". A year in brackets that only one of the two has is a word about the edition.
- A match at MusicBrainz or Discogs is left out when each title has a number that the other lacks. One more on one side alone stays good there.
- Discogs is asked last, once there is a token: for each album where the search at the other places found nothing, the front on its own page. Its pictures
  are often scans. It is done in Discogs' own thread after the links, so new music never waits for it, and with no search of its own. The page's title is
  looked at again, as an older match may be of another number.
- So albums that had none get one without a re-sync, also when a token is set later. An album whose cover the owner took away is left alone.
- Discogs failing three times, or refusing the token, ends the pass, and no album is given up for it.

## Changes
- `metadata.same_numbers`, `metadata.other_number`; `covers._matches`, `covers.not_found`, `metadata.find_release_group`, `discogs._best`, `discogs.cover_of`,
  `discogs.run_cover_pass`. The text in Settings > Services.

## Verification
- Tests with invented albums: the numbers in twenty-six pairs of titles; Discogs against a pretend one: a page from before of another number, no front, no
  page, no token, out of order, a refused token.
- Not tried: the real Discogs.

## Files modified
`server/metadata.py`, `server/covers.py`, `server/discogs.py`, `docs/using.md`, `static/index.html`, `tests/test_discogs.py`, `tests/test_metadata.py`, `tests/test_covers.py`
