# fix: a music share that goes away no longer empties the library

## Intent
A NAS share dropped off the computer for a moment. The check for new music was reading it just then, took its folders for
deleted, and 16,269 of 16,291 tracks left the library. The owner's data (likes, tags, plays) was not affected, as it is kept
apart; the library was put back from a backup.

Prompts summary:
- Found while answering "I'd like a official doc and a UI skill", on the live server after a restart.

## Design
- After reading the folders, and before anything is taken for deleted, each music folder is looked at again. One that does
  not answer, or is empty, keeps its tracks. Empty matters: a container whose volume is missing sees an empty folder.
- A folder or file that cannot be read for another reason than "does not exist" (a time-out) keeps its tracks.
- When more than 50 tracks and more than a tenth of the library are gone at once, two full scans a minute apart must agree
  before they leave. Meanwhile Settings says so. A few albums deleted still leave at once, as does a folder taken out in
  Settings.

## Changes
- `server/scanner.py`: `walk` and `_list_folders` report what could not be read; `_holds_something`, `_sure_gone`.

## Verification
- `tests/test_new_music.py` `VanishingShareTest` (6): a share that goes away while it is read, an empty mount point, a folder
  that times out, many albums gone, a folder taken out, one album deleted. Four fail on the old code; the two others are what
  must not change.
- Full Python suite: 372 OK. ruff clean.
- Not tried by pulling a real share away from the live server.

## Files modified
- `server/scanner.py`, `tests/test_new_music.py`
