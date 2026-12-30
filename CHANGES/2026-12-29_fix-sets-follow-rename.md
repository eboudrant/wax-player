# fix: a box set found online, and "not a set", go with their folder

## Intent
Prompts summary: a look over the server for faults with real data.

## Design
- What the lookup online found about a folder of singles, and the owner's "not a set", are kept by the folder's name. When that folder, one above it or one inside it was renamed, both were lost: the box fell apart into its discs until it was looked up again, its tags and likes stayed behind, and the suggestion came back.
- Before the albums are grouped, such a name that is gone now leads to the one place where its files are, with the same names inside. Two places, or fewer than half of the files that went with it: nothing is changed. A disc is looked for inside its box only: a copy elsewhere, or one that was taken out, is an album of its own.

## Changes
- `server/moved.py`: `follow_places`; `server/spelling.py`: `follow_boxes` takes the new names from its caller; `server/scanner.py`

## Verification
- New tests, which failed before: the box's folder renamed, the folder above moved, one disc renamed, and "not a set"

## Files modified
- `server/moved.py`, `server/spelling.py`, `server/scanner.py`, `tests/test_moved.py`
