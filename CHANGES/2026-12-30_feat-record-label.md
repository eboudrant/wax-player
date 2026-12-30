# feat: the original label of each album, found and kept

**Date:** 2026-12-30
**Type:** feat

## Intent
Prompts summary: the owner would like to filter the library by record label, and asked how to get the labels; of an album that several labels issued, "the original label".

## Design
This is the first step: the label is found and stored. Nothing shows it, and no answer of the API has it.

- MusicBrainz keeps the label with each release (an edition), not with the album. For an album that is matched there already, its releases are asked for: one request, more
  only when there are over 100. The album's number at MusicBrainz is all that is sent; no title, no file's name.
- The first official release counts. When its label is not known, the next one of the same year; never a later year, which is another edition. Of several releases on the first day,
  the label that most of them name, with the others of its release. A release can have two labels together. "No label" (the artist published it alone) is an answer too: none.
- `u.album_labels` in user.db, by album key: a rescan keeps it, and it follows a renamed or moved album. An album matched anew is asked for anew, one without a label after 30 days.
- A thread of its own, slowly (at least 2 seconds between albums), and waiting while new music is looked up. After five failures in a row it stops and goes on an hour later, or a day later
  when nothing was answered. Offline, nothing is asked.
- Two copies of an album are asked for once. Those that failed come after all others the next time. An answer that is not whole is not kept, and the label of an album whose
  match was withdrawn is not given any more.

Not in this step: labels in the files' tags, correcting one by hand, the page and the API.

## Changes
- New: `server/labels.py`. The table is made in `server/database.py`; `server/spelling.py`, `server/moved.py` and `server/userdata.py` take it along; `server/metadata.py` asks for a pass after its own.

## Verification
- `tests/test_labels.py`: a pretend MusicBrainz, invented names, no request leaves the computer. What is sent is checked whole: address, words and headers.
- Not tried in the running server against the real MusicBrainz.

## Files modified
- `server/labels.py`, `server/database.py`, `server/metadata.py`, `server/spelling.py`, `server/moved.py`, `server/userdata.py`, `server.py`
- `tests/test_labels.py`, `tests/test_spelling.py`, `tests/test_moved.py`, `CLAUDE.md`
