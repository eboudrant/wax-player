# Covers are found more often, and only the right ones

## Intent
Prompts summary: for an album of a series, as "Office 97", the automatic search would have taken the cover of "Office 2007": nearly the same letters. And: "add Discogs" to that search.

## Design
- A cover that nobody looks at is only taken when its title has the very same numbers.
- A match at MusicBrainz or Discogs is left out when each title has a number that the other lacks. One more on one side alone can be a year that
  somebody added, so that one stays good.
- Once there is a token, Discogs is asked last: the album's own page, and its front. Its pictures are often scans, so the others go first. Nothing is
  asked with a refused token; when Discogs does not answer, the album is tried again in the next pass.
- What was matched or picked before stays as it is. An album where nothing was found is looked for again after 30 days, or at a re-sync.

## Changes
- `metadata.numbers`, `metadata.other_number`; `covers._matches`, `metadata.find_release_group`, `discogs._best`; `discogs.cover_of`.

## Verification
- Tests with an invented series at all three, and for the covers; Discogs as the last one, without a token, without a picture, out of order, and with a refused token.

## Files modified
`server/metadata.py`, `server/covers.py`, `server/discogs.py`, `docs/using.md`, `tests/test_discogs.py`, `tests/test_metadata.py`, `tests/test_covers.py`
