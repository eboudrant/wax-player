# The number of a series counts when a cover is looked for

## Intent
Prompts summary: for an album of a series, as "Office 97", the automatic search would have taken the cover of "Office 2007": nearly the same letters.

## Design
- A cover that nobody looks at is only taken when its title has the very same numbers, however they are written: "Volume II" is "Vol. 2", "85-92" is
  "1985-1992". A year in brackets that only one of the two has, and words about the edition or the disc, do not count.
- A match at MusicBrainz or Discogs is left out when each title has a number that the other lacks. One more on one side alone stays good there.
- Titles are matched by their first 300 characters.
- What was matched or picked before stays as it is.

## Changes
- `metadata.same_numbers`, `metadata.other_number`; `covers._matches`, `metadata.find_release_group`, `discogs._best`.

## Verification
- Tests with invented albums: twenty-eight pairs of titles, a series at all three places, and titles made to be searched for long.

## Files modified
`server/metadata.py`, `server/covers.py`, `server/discogs.py`, `tests/test_metadata.py`, `tests/test_covers.py`
