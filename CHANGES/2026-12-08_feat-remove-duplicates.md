# feat: remove a duplicate copy from the UI, into a trash folder, confirmed twice

**Date:** 2026-12-08
**Type:** Feature

## Intent

The duplicate check (0.6.0) lists the copies to clean up, but the cleanup had to be done on disk. The owner can now
remove a copy from the Review list, with every safeguard a file removal needs. This is the one exception to "music
files are only read": nothing else in wax-player changes the music folders.

### Prompts summary

1. "so now the duplicates get fixed?" (no: the check only reports).
2. "I think we should be able to fix from UI with a big confirmation box when it comes to delete files, maybe double
   confirmation." The plan (trash folder, two confirmations, off by default, LAN only) was approved: "Yes, build it".
3. "Then test it with a sample data set and if ok release it."

## Design

- **Off by default**: Settings > Library > "Allow removing duplicate copies" (`allow_file_removal` in settings). The
  music must be mounted writable (Docker: without `:ro`); Settings says so when it is not.
- **LAN only**: refused for any request carrying Cloudflare headers (the tunnel), the setting included.
- **Two confirmations**: the first lists every file that moves, its size, the folder, and the copy kept; the second asks
  to type the album title (any case). The server checks the typed title again.
- **What can go**: only a copy in a duplicate group, never the copy the request keeps (the suggested one, or the one
  chosen with "Keep this one"), never when the kept copy's files are missing (so never the last copy). For an error
  (one folder, tags that disagree), only that album's tracks.
- **A trash, not a deletion**: files move to `.wax-trash/<time>/` at the top of their music folder (same share: a
  rename; the scan skips dot folders), keeping their paths, so they can be restored by hand. The whole album folder
  moves only when nothing else is in it but cover images and rip files (cue, log, m3u, nfo...); otherwise only the
  tracks move.
- **Empty trash…**: deletes for good, confirmed twice; the second step needs exactly `DELETE`.
- **Owner data**: likes, tags, plays and history of the removed copy move to the kept copy; the library rescans.

## Changes

- `server/trash.py` (new): `plan`, `remove`, `empty`, `status`, `allowed`/`set_allowed`, `through_tunnel`.
- API: `GET /api/library/trash`; `POST /api/library/removal`, `/api/library/remove/plan`, `/api/library/remove`,
  `/api/library/trash/empty`.
- Settings > Library: the setting with its explanation, the trash line and Empty trash…; the Review list gets
  Remove… and "Keep this one"; a confirmation dialog in two steps above the list.
- Demo: removal pretended in `demo/fake-api.js` (nothing exists to remove); the screenshot mock uses it.
- README (feature, "Removing duplicate copies"), install skill rule, compose comment, CLAUDE.md.

## Verification

- `tests/test_trash.py` (10 tests in a temp music folder): off by default, whole folder with cover and log, a folder
  with other music keeps it, never the kept copy or a non-duplicate, kept copy missing, typed title, tunnel refused,
  read-only folder explained, same-folder error, emptying (exactly DELETE).
- `tests/demo.test.js`; screenshot tests `remove-step1.png`, `remove-step2.png` (desktop and mobile), the whole flow
  through the dialogs; the suite passed 3 times in a row without retries.
- End to end on a sample library (generated FLAC 24/96, FLAC, MP3 files with tags, a cover, a log, an .ogg; a test
  server on another port, no devices): 1 error and 3 warnings found; removed from the UI with both confirmations; the
  whole MP3 folder in `.wax-trash`, the 24/96 copy untouched, the like moved, the rescan dropped the copy; a folder with
  an .ogg kept it; the error album moved only its 2 tracks; refusals (setting off, Cloudflare header, lowercase delete);
  emptying the trash from the UI. 0 duplicates left.
- `ruff format`, `ruff check`, `bandit`, the full unittest suite (209).

## Files modified

- `server/trash.py` (new), `server/handler.py`
- `static/index.html`, `static/js/settings.js`, `static/styles.css`
- `demo/fake-api.js`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, screenshots
- `tests/test_trash.py` (new), `tests/demo.test.js`
- `README.md`, `skills/install-wax-player/SKILL.md`, `docker-compose.synology.yml`, `CLAUDE.md`
