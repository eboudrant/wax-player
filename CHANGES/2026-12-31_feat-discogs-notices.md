# The notices that Discogs' API terms ask for

## Intent
Say where Discogs' data come from, beside them. Prompts summary: "only the notices".

## Design
- "Data provided by Discogs." with a link: under Discogs' covers in the picker, and under an album's cover that was picked there.
- The link leads to the release or master that the cover is from. The server remembers it from the picker's search and keeps it with the cover, in the place of the
  picture's address, which nothing read. A cover picked before leads to the album's page at Discogs, else to Discogs.
- The sentence about the API and the trademark in Settings > Services and in the guide.
- A cover from Discogs is known by its picture: a set that shows the cover picked for one of its discs has the line too.

## Changes
- `cover_page` in an album's answer: "" for a cover that is not from Discogs.

## Verification
- `tests/test_discogs.py`, and a page test for the line.

## Files modified
- `server/discogs.py`, `server/covers.py`, `server/database.py`, `static/index.html`, `static/styles.css`, `static/js/album.js`, `static/js/covers.js`, `static/js/discogs.js`,
  `docs/using.md`, `shared/api.json`, tests
