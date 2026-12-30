# fix: tags that spell accents in two ways are one album

## Intent
Prompts summary: a look over the server for faults that hide or split an album.

## Design
- Unicode can write "é" as one character or as "e" and an accent. Files tagged on different systems can differ in it, and it cannot be seen. An album with both was two albums of the same name, and an artist was there twice.
- Tags and cue sheets are read in one spelling now. Paths stay as the disk has them (`server/spelling.py`).
- The first scan after the update puts the names already in the library in that spelling, without reading a file again, and groups the albums anew. Likes, tags and plays follow, as at any change of the grouping. A cover that somebody chose wins over one that was found, and a folder renamed just before the update is still recognised. Music files are never changed.

**What a user sees:** such an album is one album after the next scan.

- A tag, a name or a line of more than 10,000 characters is left as it is, and a "cue sheet" of more than 1 MB is left out: bringing a long run of accents into one spelling can take minutes.

## Changes
- `server/tags.py`: `parse_probe`, `read_cue`; `server/scanner.py`: `_one_spelling`, `GROUPING_VERSION` 7

## Verification
- New tests, which failed before: four files tagged in two ways, a library that holds them as two albums, with a like or a chosen cover on the one that goes, and a folder renamed before the update

## Files modified
- `server/scanner.py`, `server/tags.py`, `tests/test_spelling.py`
