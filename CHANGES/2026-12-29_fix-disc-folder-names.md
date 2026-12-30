# fix: a rip without tags in CD1/ and CD2/ is one album

## Intent
Prompts summary: a look over the server for faults that hide or split an album.

## Design
- An album without tags is named after its folder. With disc subfolders that was "CD1" and "CD2": two albums, without the album's name anywhere.
- A title that is only the number of a disc is no title. Such a disc joins the others of its folder; when none of them has a title, the album is named after the folder above, as an album without disc subfolders is. "CD1 Speak" and the like stay titles of their own.
- Discs like that which the owner has put in a set by hand stay as they are, with the names given to them there.
- A folder called only "Lu - " gives its album that name; it was empty.
- The first scan after the update groups the albums anew. Likes, tags and plays follow. No file is read again.

**What a user sees:** "Bo - Tides/CD1" and "/CD2" without tags are one album, "Tides", with two discs.

## Changes
- `server/scanner.py`: `_untitled`, `_disc_folder_titles`, `GROUPING_VERSION` 8

## Verification
- New tests, which failed before: two discs without tags, one alone, and one without tags beside one that has them

## Files modified
- `server/scanner.py`, `tests/test_multidisc.py`
