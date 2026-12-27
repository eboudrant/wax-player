# Files numbered anew keep their likes

## Intent
When a song is put at the front of an album, the files after it get other numbers: 02 becomes 03, 03 becomes 04. What was liked, played or put in a playlist then stayed with the name and not
with the music, so a like, or a line of a playlist, was suddenly about another song.
**Prompts summary:** found while playlists were read by a second reader; a playlist must not play the wrong song.

## Design
- wax-player already follows a file that is renamed inside its album, when its old name is gone. Now also when another file has taken that name. Before a scan reads a changed file again,
  it notes what the library knew of it: size, length, title. The note is kept in the library's own database until it was used, so a scan that is stopped halfway is made good by the next one. After a day it is not used any more.
- **A file is known again** in its album by its size, length and title; else by size and length; else (a program wrote the new number into the tags too) by length and title. Each time only
  when exactly one fits. The title alone is not enough, and of the same song several times in an album nobody can say which is which: there everything stays with the names, as before.
- All names change at once, so two files that swap their names swap what they have. It is all or nothing: after an error in the middle nothing has changed, and the next scan does it.
- **Nothing goes to a name before it is known what became of the song that had it.** Else two songs would share their likes, and nobody could take them apart again. Where that is not
  sure, everything stays with the names, as before.
- **A song that is gone while another has its name** no longer lends its like to that other one. What it has is kept, and is there again when the file comes back to the album, also when
  the album's folder has another name by then. In a playlist it is a track whose file is gone.
- While a file of a folder is still being written, the files of it that the library knows wait too: half of an album numbered anew would show songs under names that are not theirs yet.
  They wait for an hour at most.
- A line of a playlist never follows a name that the file before it gave up.
- A better copy of a song under the same name, or a title put right in it, changes nothing: the like stays.
- No file is read for this beyond what a scan reads anyway, and none is changed. There is one new table, in the library's database, which can always be made again.

**As before, and not changed here:**
- What went to another song in the past stays there: only files that are read from now on are looked at.
- A better copy that is also numbered anew, and the same song several times in an album: the data stays with the names.
  Not as before, but rare: when a song of that album is deleted in the same scan, the data of its last song stays under a name that no file has any more, and shows nowhere.
- A new song put under the name of a deleted one has the like of that one: it cannot be told from a better copy.
- When the album's title in the tags is changed in the same moment as the numbers, the data stays with the names.
- What is liked or played after a scan was stopped and before the next one has read the folder stays with the name, and may then be moved with it.
- A song that is set aside is not found again when the album got another title in its tags since. Its like is kept, but shows nowhere.

## Changes
- `server/moved.py`: what the files were (`note`), and how each is known again; `server/scanner.py` calls it before it reads; `server/userdata.py`: all moves at once; `server/playlists.py`.

## Verification
- Tests: a song put in at the front, two that swap, all in a circle, one taken out with the rest moving up, one that comes back later, tags written too, a better copy in the same place, one
  deleted before or after, the folder renamed afterwards, two albums in one folder, the same song twice, a better copy numbered anew, titles put right, one track that gets another album too, one of two copies deleted, a file still being written, one written over with itself, one that never ends, a scan that was stopped at three places, notes that are too old, an error in the middle. They look at the likes, the
  plays and a playlist.
- 1,600 invented libraries with songs put in, deleted and mixed at random, in one or three steps: nothing that was right before this change is wrong after it.
  (A deletion together with a better copy is not among them: see above.)
- 800 more, with a song that is several times in its album: much more is right than before, but not everything that was. Of what was right, 1 in 70 shows nowhere after one step, and after
  three steps 1 in 11 is on another song: what stayed with the names in one step does not find back in the next.
- With 40,000 files on this machine: 0.03 s when one file changed, 0.3 s when all have new tags, 2.4 s when all are numbered anew.
- All the Python tests. Not tried on a NAS.

## Files modified
- `server/moved.py`, `server/scanner.py`, `server/userdata.py`, `server/playlists.py`, `tests/test_moved.py`
