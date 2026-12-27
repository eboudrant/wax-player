# Files numbered anew keep their likes

## Intent
When a song is put at the front of an album, the files after it get other numbers: 02 becomes 03, 03 becomes 04. What was liked, played or put in a playlist then stayed with the name and not
with the music, so a like, or a line of a playlist, was suddenly about another song.
**Prompts summary:** found while playlists were read by a second reader; a playlist must not play the wrong song.

## Design
- wax-player already follows a file that is renamed inside its album, when its old name is gone. Now also when another file has taken that name. Before a scan reads a changed file again,
  it notes what the library knew of it: size, length, title. The note is kept in the library's own database until it was used, so a scan that is stopped halfway loses nothing.
- **A file is known again** in its album by its size, length and title; else by size and length; else (a program wrote the new number into the tags too) by length and title; else (a better
  copy, numbered anew at the same time) by its title. Each time only when exactly one fits. The same song several times in an album is taken in its order.
- All names change at once, so two files that swap their names swap what they have.
- **Nothing goes to a name before it is known what became of the song that had it.** Else two songs would share their likes, and nobody could take them apart again. Where that is not
  sure, everything stays with the names, as before.
- **A song that is gone while another has its name** no longer lends its like to that other one. What it has is kept, and is there again when the file comes back to the album, also when
  the album's folder has another name by then. In a playlist it is a track whose file is gone.
- While a file of a folder is still being written, that folder waits.
- A line of a playlist never follows a name that the file before it gave up.
- A better copy of a song under the same name, or new tags in it, change nothing: the like stays.
- No file is read for this beyond what a scan reads anyway, and none is changed. There is one new table, in the library's database, which can always be made again.

**As before, and not changed here:**
- A new song put under the name of a deleted one has the like of that one: it cannot be told from a better copy.
- When the album's title in the tags is changed in the same moment as the numbers, the data stays with the names.

## Changes
- `server/moved.py`: what the files were (`note`), and how each is known again; `server/scanner.py` calls it before it reads; `server/userdata.py`: all moves at once; `server/playlists.py`.

## Verification
- Tests: a song put in at the front, two that swap, all in a circle, one taken out with the rest moving up, one that comes back later, tags written too, a better copy in the same place, one
  deleted before or after, the folder renamed afterwards, two albums in one folder, the same song twice, a file still being written, a scan that was stopped. They look at the likes, the
  plays and a playlist.
- 1,600 invented libraries with songs put in, deleted and mixed at random, in one or three steps: nothing that was right before this change is wrong after it.
- With 40,000 files on this machine: 0.03 s when one file changed, 0.3 s when all have new tags, 2.2 s when all are numbered anew.
- All the Python tests. Not tried on a NAS.

## Files modified
- `server/moved.py`, `server/scanner.py`, `server/userdata.py`, `server/playlists.py`, `tests/test_moved.py`
