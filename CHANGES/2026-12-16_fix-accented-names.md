# fix: likes, plays, tags and covers follow albums with accented names from a Mac to a NAS

## Intent
Restoring a Mac's backup on a NAS lost the owner's data for tracks and albums with accents in their names.

Prompts summary:
- "prepare for deployment on Synology NAS", then "Yes, go ahead" to the plan: this is its change A.

## Design
- macOS gives accented file names in one Unicode form (NFD), a NAS usually stores the other (NFC). The owner's data is
  keyed by file path and album key, so the same album had another key.
- After each full scan, a key that is not in the library, while the same name in the other form is, takes the library's
  form. It works in both directions, and also when no file changed, as after a restore.
- A key that is in the library is never changed. A name that exists twice, in both forms, is ambiguous and left alone.
  Where both keys have data, the library's wins and the other row stays: nothing is deleted.
- Box sets found online and sets made by hand are followed too, and the albums grouped again in the same scan.
- A saved queue finds its tracks in either form.

## Changes
- `server/spelling.py` (new), `server/scanner.py` (`scan`), `server/database.py` (`track_ids_by_path`), `CLAUDE.md`.

## Verification
- `tests/test_spelling.py` (7): every table, a scan with nothing new, other data untouched, a conflict, a set, a box, a queue.
- Full Python suite: 355 OK. ruff and bandit clean.
- A rehearsal in a Linux container, with silent stand-ins for a real library (16,291 files, names in NFC) and a real backup:
  all 1272 albums the same, and every play, listen, tag, cover, info, loudness and Discogs link attached. Before: about 3 %
  of plays and 32 albums lost.
- On a copy of the Mac's own data: nothing changes, in 14 ms.

## Files modified
- `server/spelling.py`, `server/scanner.py`, `server/database.py`, `tests/test_spelling.py`, `CLAUDE.md`
