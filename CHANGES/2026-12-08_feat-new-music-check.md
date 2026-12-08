# feat: new music found between scans, added track by track while it is copied

## Intent
New music copied to the music folder showed up only at the hourly scan (or with Rescan now), and a scan during a copy
added what was there: tracks missing, a half-copied file read.

Prompts summary:
- "if I add new music to the folder, will it get added automatically and quickly?"
- "also beware that when you detect the file the copy might be in progress"
- "don't wait the copy finish, load progressively and try to detect when copy finish"
- "how is the check every 10s ... heavy operation?", then "ok, make it a setting default to 5min"

## Design
- **The folder check**: every few minutes (Settings > Library > Look for new music: off, 1, 5, 15 or 60 minutes; default
  `SCAN_CHECK_MIN=5`) the scanner reads only the folders' dates (a file added, removed or renamed changes its folder's)
  and compares them with the last look; the files of a folder new, gone or changed are then read, quietly (no progress
  shown). Measured from this Mac over the network share: 2,000 folders in 17 to 20 s; on the NAS's own disks far less.
  A slow look waits longer before the next one (5 times its duration). The hourly full scan stays (tags edited in place
  change no folder's date) and records every folder's date for the check.
- **A copy in progress**: a new or changed file is read once its own copy is done: written at least 10 s ago
  (`FILE_QUIET`) and unchanged since the last look (a file first seen with an old date was moved in whole: read at
  once). So an album fills in during the copy, each track a few seconds after its copy. A file still being written is
  never read (before: read half copied, its length from the header, until the next hourly scan).
- **When the copy is over**: a folder with a file waiting, or one read after waiting, is "arriving", looked at every
  10 s (`RECHECK_SECONDS`, longer when a look is slow), with the folders new beside or under it (the next disc, the next
  album of a copy of several). Nothing arrived for 30 s (`FOLDER_QUIET`): the album is complete. Until then album info,
  loudness and the duplicate check skip it (and the trash refuses it); once complete, the album info pass and the
  loudness pass are asked for.
- **In the page**: an "Arriving" mark on the album's tile, "Arriving · 4 tracks so far" on its page (shown again as tracks
  come), the album list reloaded when albums start or finish arriving, the status asked for every 5 s meanwhile, and in
  Settings "New music arriving in 2 folders".
- Off (0): only the hourly scan and Rescan now, for a NAS whose disks should sleep; those still wait for a copy to end.
- Tests and scans run directly (`scan(...)`) read what is there; the background loop settles (`settle=True`).

## Changes
- `server/scanner.py`: `watch_step`, `_settle`, `_changed_folders`, `_folder_dates`, `_around_arrivals`, `arriving_folders`,
  `arriving_album_ids`, `album_ids_in`, `check_minutes` / `set_check_minutes`, `scan(settle, folders)`, `walk(dirs)`,
  `refresh_art(folders)`, the background loop; `state()` gives `check_min` and `arriving`.
- `server/config.py`: `SCAN_CHECK_MIN`. `server/handler.py`: `POST /api/settings/scan_check`, `arriving` on albums.
- `server/metadata.py`, `server/loudness.py`, `server/duplicates.py`, `server/trash.py`: arriving albums wait.
- `static/js/library.js`, `static/js/album.js`, `static/js/init.js`, `static/js/settings.js`, `static/index.html`,
  `static/styles.css`: the marks, the refresh, the setting.
- `demo/fake-api.js`, `demo/fake-data.js`, `tests/screenshots/fixtures.js`: the setting, `check_min`, `arriving`.
- `README.md`, `skills/install-wax-player/SKILL.md`, `CLAUDE.md`.

## Verification
- `tests/test_new_music.py`: an album fills in while copied (a file being written waits, a finished one is read, the
  album complete after 30 quiet seconds and the slow work asked for once); a file moved in whole is read at once; the
  folder check finds a new folder and a removed one; the next disc and the next album of a copy are found without the
  folder check; album info, loudness, duplicates and the trash wait for a complete album; the setting.
- The real background loop on a simulated slow copy (shortened timings): the first track read while the second was being
  copied, the second after its copy, the album complete 4 s later and the album info pass asked for then.
- `python -m unittest discover -s tests`, ruff, bandit, `node --test`: pass. Screenshot tests: pass, new
  `library-arriving.png`.

## Files modified
- `server/scanner.py`, `server/config.py`, `server/handler.py`, `server/metadata.py`, `server/loudness.py`,
  `server/duplicates.py`, `server/trash.py`
- `static/js/library.js`, `static/js/album.js`, `static/js/init.js`, `static/js/settings.js`, `static/index.html`, `static/styles.css`
- `demo/fake-api.js`, `demo/fake-data.js`
- `tests/test_new_music.py`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/library-arriving.png`
- `README.md`, `skills/install-wax-player/SKILL.md`, `CLAUDE.md`, `CHANGES/2026-12-08_feat-new-music-check.md`
