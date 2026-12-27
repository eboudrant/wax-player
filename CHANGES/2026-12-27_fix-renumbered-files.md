# Files numbered anew keep their likes

## Intent
When a song is put at the front of an album, the files after it get other numbers: 02 becomes 03, 03 becomes 04. What was liked, played or put in a playlist then stayed with the name and not
with the music, so a like, or a line of a playlist, was suddenly about another song.
**Prompts summary:** found while playlists were read by a second reader; a playlist must not play the wrong song.

## Design
- wax-player already follows a file that is renamed inside its album, when its old name is gone. Now also when another file has taken that name. Before a scan reads a changed file again,
  it notes what the library knew of it: size, length, title.
- **A file is known again** by its size, length and title, else by size and length, else (when a program wrote the new number into the tags too, so the size is another) by length and title.
  Each time only when exactly one fits.
- All names change at once, so two files that swap their names swap what they have.
- **A song that is gone while another has its name** no longer lends its like to that other one. What it has is kept, as for any file that is gone, and is there again when the file comes back
  within 90 days. In a playlist it is a track whose file is gone.
- A better copy of a song under the same name, or new tags in it, change nothing: the like stays.
- No file is read for this beyond what a scan reads anyway, and none is changed. No table is changed.

**Not covered:** when only some of the renamed files are there at the moment of a scan, what is about the others can stay with the name.

## Changes
- `server/moved.py`: what the files were before the scan, and the three ways to know one again; `server/scanner.py` hands them over; `server/userdata.py`: all moves at once.

## Verification
- Tests: a song put in at the front, two that swap, all in a circle, one taken out with the rest moving up, one that comes back later, tags written too, a better copy in the same place. Each
  looks at the likes, the plays and a playlist, and once more after a second scan. With the new step taken out, they fail.
- All the Python tests.

## Files modified
- `server/moved.py`, `server/scanner.py`, `server/userdata.py`, `tests/test_moved.py`
