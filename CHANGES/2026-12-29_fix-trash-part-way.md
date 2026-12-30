# fix: a copy that could only be moved in part keeps what is its own

## Intent
Prompts summary: a look over the server for faults; Tidy up tried with a move that fails.

## Design
- When moving a duplicate copy to the trash stopped after some of its files (a full disk, a file in use), the album's tags, like, corrections and cover went to the copy kept, while the rest of the album was still in the library without them.
- They go once none of its files is left. Until then only what belongs to the tracks that did move goes along: their likes, plays and playlists.
- What moved is told by the files: gone from their place, and in the trash. Before, a folder moved in part counted as not moved at all.

**What a user sees:** after such an error the album is still there with its tags and its cover, and can be moved again.

## Changes
- `server/trash.py`: `_move`

## Verification
- New tests, which failed before: a move that stops after the first file and is finished later, and a folder that was moved in part

## Files modified
- `server/trash.py`, `tests/test_trash.py`
