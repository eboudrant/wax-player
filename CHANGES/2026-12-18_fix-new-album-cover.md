# fix: a new album shows its cover on the wall, and is looked up, as soon as it is found

## Intent
After a new album was copied to the music folder, it showed up on an open page's wall without its cover, and the cover only
appeared after the next full scan (hourly) or a reload. The album info and the automatic cover search also waited for that scan.

Prompts summary:
- "I just imported a new album and no cover was found, or once found the cover wasn't updated in the grid": find out why,
  on the live servers, then fix it.

## Design
What happened (the folder check every minute, a copy that kept the files' dates, over before the check found it):
- `_settle` reads a file at once when its date is old, so a finished copy is never "arriving". The folder check read every
  track, regrouped the albums (the counter the page polls changed: it reloaded its list), then made the cover from the
  folder image. Nothing told the page again, so the tile stayed blank. The album page, loaded fresh, had the cover.
- The slow work (album info, loudness, then the cover search) starts when an arriving folder becomes quiet. A folder that
  was never arriving never got there: it waited for the next full scan.
- The automatic cover search did not skip albums still being copied, unlike the album info and loudness: their folder image
  may come after the tracks. A cover it found in the background did not reach an open page either.

The fix:
- The folder check tells open pages once, after the covers of what it read are made (`rebuild_albums(announce=False)`,
  then `refresh_art`, then `albums_changed()`). A cover copied after the tracks, with no track changed, also tells them.
- A folder whose files were read and where nothing more is coming in is complete at once: `watch_step` starts the slow
  work for it, as for a folder that stopped arriving.
- `covers.albums_without_cover` leaves arriving albums alone; each cover the automatic pass finds tells open pages.
- `scanner.albums_changed()` is the one place that bumps the counter (`regrouped` in `/api/status`); the page's poll is
  unchanged.

## Changes
- `server/scanner.py`: `albums_changed`, `rebuild_albums(announce=...)`, the folder check's order and its `complete` count,
  `watch_step` starts the slow work for a copy already over.
- `server/covers.py`: `albums_without_cover` skips arriving albums; `run_auto_pass` tells open pages about a cover found.

## Verification
- `tests/test_new_music.py`: a finished copy found by the folder check (the counter changes after the cover is stored, and
  the slow work starts); a cover copied after its tracks (the counter changes); the cover search waits for a complete album.
  `tests/test_covers.py`: a cover found by the automatic pass changes the counter. All four failed before the fix.
- `ruff format`, `ruff check`, `bandit`, and the whole unittest suite pass.

## Files modified
- `server/scanner.py`, `server/covers.py`, `tests/test_new_music.py`, `tests/test_covers.py`, `CHANGES/2026-12-18_fix-new-album-cover.md`
