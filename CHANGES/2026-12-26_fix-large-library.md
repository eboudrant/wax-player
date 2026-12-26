# The library stays quick with a long history

## Intent
The album list, an album's page and the list of all tracks became slower with each track listened to.
**Prompts summary:** review the code for faults and slow places, prove each one with a test or a figure, and fix it. Nothing that changes how it looks or works.

## Design
Everything that was played is kept, so what reads the history has to look up its few rows, not go through all of them. In four places SQLite picked the index
of the profile, that is all of a person's plays, once for each album or track:

- the plays of each album, in the album list and in the library's statistics, also in a library without any set
- the last play of each track in the list of all tracks
- the time heard of each track on an album's page, which is also read when an album starts to play

One database connection serves everybody, so meanwhile every other page and client waited too.

Measured on pretend libraries, on a Mac (a NAS is slower):

| | before | now |
|---|---|---|
| Album list, 1,000 albums, 15,000 listens | 0.9 to 1.9 s | 0.01 to 0.02 s |
| All tracks by last play, the same library | over 4 s | 0.03 s |
| An album's page, the same library | 66 ms | under 1 ms |
| Album list, 8,000 albums, 200,000 listens | over 8 s | about 0.25 s |
| An album's page, the same library | 950 ms | under 1 ms |

- `CROSS JOIN` and a `+` before the column say which index to use, as in `history.resume_point`.
- Two small indexes answer what the album list asks about the tracks. Without them it read the whole table, from the disk when nobody had looked for a while:
  2.7 s after 12 seconds of rest, now 0.2 s.
- After new music all albums are grouped again. The same few folder names were taken apart for each track; they are remembered now. With 100,000 tracks others
  waited 2.6 s for it, now 1.3 s.

## Changes
- `server/database.py`: the plays of an album, `list_tracks`, `get_album`, `_loudness`' discs, the indexes `tracks_disc` and `tracks_disc_name` (made at the next start).
- `server/libstats.py`: the plays of an album.
- `server/scanner.py`: `strip_disc`, `album_folder` and `album_group` remember their last answers.

## Verification
- `tests/test_large_library.py`: counts SQLite's own steps, so the speed of the computer plays no part. 3,000 listens more must not add work to any of the four
  questions; before, each did 74 to 216 times as much. The numbers shown stay the same, for two people. The album list reads no track from the table.
- All the Python tests, ruff and bandit.

## Files modified
- `server/database.py`, `server/libstats.py`, `server/scanner.py`
- `tests/test_large_library.py` (new)
