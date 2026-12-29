# fix: a file that seemed damaged is tried again

## Intent
Prompts summary: a music file that cannot be read during a short fault of the disk counted as damaged until it changed or the server started again. A second try some time later, and few tries, so that a really broken file is not read again and again.

## Design
A file that opens but gives no music is taken for damaged, and said in Settings. During a short fault of a disk that can be a good file. Now it is read again after ten minutes, then after an hour, then after six; after that it is left alone until
it changes or the server starts again, as before. The check for new music does these tries, and so does the full scan.

- Likes, plays and playlists of moved files in its folder wait for the first two of these tries, about an hour, as they do for a file that cannot be read: else what was given to that song could be lost.
- A file that goes, that nobody may read any more, or that is put back as the library knows it is not taken for damaged any longer. One whose folder is only out of reach still is.

## Changes
- `server/scanner.py`: `_is_damaged`, `_not_damaged`, `_tried_again`, `scan`, `watch_step`

## Verification
- `tests/test_new_music.py`: a file that is good again comes into the library; a broken one is read four times in all.

## Files modified
- the files above, `tests/test_moved.py`
