# fix: music whose name begins with a dot is shown

## Intent
Prompts summary: a look over the server for faults that hide music.

## Design
- An album folder like "...And More", an artist folder like ".38 Something" or such a track was taken for a hidden file, and never shown: nothing said so.
- Hidden is what a system or a program hides: a dot and then a letter, a sign or a space (`.DS_Store`, `._track.flac`, `.wax-trash`). Two dots, or a dot and a digit, begin a name like any other.
- One question for all that ask it: `libraries.hidden`. The trash asks it too: such a track that is no part of the album keeps its folder where it is.

**What a user sees:** such albums and tracks appear after the next scan.

## Changes
- `server/libraries.py`: `hidden`; used by the scan, the folder check, covers, the folder picker and the trash

## Verification
- New tests with real files, which failed before: a full scan, the folder check, the cover, what stays hidden, and the trash

## Files modified
- `server/libraries.py`, `server/scanner.py`, `server/art.py`, `server/covers.py`, `server/trash.py`, `tests/test_new_music.py`, `tests/test_trash.py`
