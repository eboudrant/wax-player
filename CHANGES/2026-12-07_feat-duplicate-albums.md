# feat: duplicate albums check, an error in one folder, a warning across folders, cleaned up by hand

**Date:** 2026-12-07
**Type:** Feature

## Intent

A user reported the same album twice on the cover wall (the same album copied in two folders, or two editions with
different tags). wax-player groups albums by folder and title, so every copy on disk is its own album; nothing told the
owner. The check lists them, says which copy is the best to keep, and leaves the cleanup to the owner.

### Prompts summary

1. A user's screenshot of an album shown twice: "are we protected against duplicates and can you check my library?"
   (not protected; the owner's library holds 7 groups of identical copies and about 60 same-title variants).
2. A second example: one album as a CD rip and as a 24/96 release, the second with every musician in the artist tag.
3. "We should add duplicate check: same folder: error; different folder: warning, user should clean up, app should
   propose to keep the better version. This is for album dups detection, not tracks." Then "in any case cleanup needs
   to be manual" and "go build it".

## Design

- **Matching** (`server/duplicates.py`): the title without case, punctuation or a trailing year ("Viva Tu (2024)" =
  "Viva Tu", "Compilation: X" = "Compilation- X"); the main artist is the first name of a multi-value tag, without
  "The" ("Anouar Brahem;Dave Holland" = "Anouar Brahem", "The Prodigy" = "Prodigy"). Placeholder titles
  ("Unknown Title") are left out.
- **Error**: two albums in the same folder with the same title, whatever the artist: the folder's tags disagree or it
  holds two copies. No copy is suggested: the fix is the tags or the extra files.
- **Warning**: the same title and main artist in different folders (a folder and its parent count as different).
- **Copy to keep**: lossless first, then bit depth, sample rate, the most tracks, cover art, the shortest folder path.
  A group whose files have the same sizes is marked "same files".
- **Manual cleanup only**: wax-player never deletes, moves or retags a file, and offers no button that does. The
  dialog copies a folder path; the next scan clears what was removed.
- Computed when asked (a few ms for 1,275 albums), nothing stored. Albums only, not single tracks.

## Changes

- `server/duplicates.py` (new): `title_key`, `artist_key`, `find()`.
- `GET /api/library/duplicates`: `{errors, warnings, groups: [{level, title, artist, same_files, albums: [...]}]}`.
- Settings > Library: "Duplicate albums: N errors, M warnings" and a Review… dialog (each copy with its cover, format,
  tracks, length and folder; Keep, "can remove" and a copy-path button; a cover or title opens the album).
- Demo and screenshot mock: invented duplicates of the first albums (one error, two warnings).

## Verification

- `tests/test_duplicates.py`: title and artist keys, error vs warning, the copy to keep, same files and tie breaks,
  placeholders, errors first. `tests/demo.test.js`: the demo's answer.
- Screenshot test `duplicates.png` (desktop and mobile).
- On the owner's library (read only): 2 errors (tags that disagree in one folder) and 79 warnings; the 24/96 or FLAC
  copy is the one to keep where there is one.
- `ruff format`, `ruff check`, `bandit`, the full unittest suite.

## Files modified

- `server/duplicates.py` (new), `server/handler.py`
- `static/index.html`, `static/js/settings.js`
- `demo/fake-api.js`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`
- `tests/test_duplicates.py` (new), `tests/demo.test.js`
- `tests/screenshots/desktop/duplicates.png`, `tests/screenshots/mobile/duplicates.png` (new)
