# Box sets: review fixes (failed lookups, split albums, stale album list, compilations)

## Intent
The owner asked for a review of all the code ("please review all the code"), then "Yes, fix them" for the 4
important findings, all in the box set and multi-disc grouping work.

## Design
- A box found earlier is kept when its re-lookup fails. Before, a changed folder (one retagged track) plus a
  MusicBrainz error replaced the `found` row with `error`, and the box split back into its albums for a day. Now the
  found row stays (with its old signature, so the next pass looks it up again); only a real answer changes it.
- When an album splits (a box no longer found, or a stray track leaving), the owner's data follows each track:
  - plays move with their track path to the album that track is in now;
  - tags and the like go to every album the old one became, when the old one is gone;
  - the picked cover and album info found online follow only a plain merge or rename (one new album).
  Before, all of it went to whichever child album came last.
- The browser reloads its album list when albums were regrouped in the background (box sets found after a scan).
  `/api/status` carries `regrouped`, a counter bumped by every `rebuild_albums`. Before, the old separate albums
  stayed listed, and opening one said "album not found".
- Compilation boxes are candidates: "Various", "Various Artists", "VA" and an album without an album artist tag whose
  tracks have many artists all count as the same (various) artist. On the owner's library this adds 3 folders.

## Changes
- `server/boxsets.py`: keep found rows on lookup errors; `_unit_artist`.
- `server/scanner.py`: moves are old key -> new keys, plus each moved track's new key; `grouping_count`.
- `server/userdata.py`: `move_album_keys` handles splits.
- `server/handler.py`: `regrouped` in `/api/status`.
- `static/js/init.js`: reload albums when `regrouped` changes.

## Verification
- `tests/test_boxsets.py`: a found box survives a MusicBrainz error after its folder changed; a split box puts the tag
  and like on each album and the play on its track's album, and bumps the counter; compilation artist rules.
- All 104 Python tests pass; ruff and bandit clean.

## Files modified
- `server/boxsets.py`, `server/scanner.py`, `server/userdata.py`, `server/handler.py`, `static/js/init.js`,
  `tests/test_boxsets.py`, `CHANGES/2026-12-06_fix-box-set-review.md`
