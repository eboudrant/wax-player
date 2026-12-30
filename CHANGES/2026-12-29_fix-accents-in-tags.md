# fix: tags that spell accents in two ways are one album

## Intent
Prompts summary: a look over the server for faults that hide or split an album.

## Design
- Unicode can write "é" as one character or as "e" and an accent. Files tagged on different systems can differ in it, and it cannot be seen. An album with both was two albums of the same name, and an artist was there twice.
- Tags and cue sheets are read in one spelling now. Paths stay as the disk has them (`server/spelling.py`).
- The first scan after the update puts the names already in the library in that spelling, without reading a file again, and groups the albums anew. Likes, tags and plays follow, as at any change of the grouping. Music files are never changed.

**What a user sees:** such an album is one album after the next scan.

## Changes
- `server/tags.py`: `parse_probe`, `read_cue`; `server/scanner.py`: `_one_spelling`, `GROUPING_VERSION` 7

## Verification
- New tests, which failed before: four files tagged in two ways, and a library that holds them as two albums, with likes on the one that goes

## Files modified
- `server/scanner.py`, `server/tags.py`, `tests/test_spelling.py`
