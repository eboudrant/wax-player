# Choose album covers, and a cover for albums that have none

## Intent
The owner noticed albums without covers that Roon used to show, asked whether covers could come from websites, then:
"I'd like a way to browse all possible cover and select the one I want", "maybe one by one, on demand", and "but if
there's no cover lets add the 1st one automatically".

## Design
- On the album page, "Change cover" (or "Find a cover" when there is none) opens a picker over the album. It lists every
  candidate, grouped by source, each source loading on its own:
  - Your files: every image in the album folder and the picture embedded in the tracks.
  - MusicBrainz / Cover Art Archive: the front of each release of the album's release group (the match found by the
    album info pass, or a new search).
  - Apple (iTunes Search API) and Deezer (public search API). Both are free and need no key.
  A search box replaces the album's artist and title in the online searches ("Artist - Album" for MusicBrainz).
- Fat server, thin client: thumbnails go through `/api/covers/image`, which only fetches HTTPS from known image hosts
  (coverartarchive.org, archive.org, mzstatic.com, dzcdn.net, also after redirects), up to 15 MB, image types only.
- A picked image becomes thumbnails like any other art (content-addressed `data/art/<hash>-<size>.jpg`, so the Evo sees
  a new URL). The choice is kept in `user.db` (`u.album_covers`, keyed by album key), so it survives rescans and wins over
  the art in the files. "Back to the cover from your files" forgets it.
- Albums with no art in their files get a cover automatically, in the background after the album info pass. Only sure
  matches are used: first the front cover of the MusicBrainz release group matched by the album info pass, then the
  first Apple, then Deezer, result whose title (0.8) and artist (0.6) are close. Nothing sure: the album keeps no
  cover and is tried again in 30 days. An automatic cover gives way to art that appears in the files later. A cover the
  owner removes is not picked again. Nothing is written to the music folders.

## Changes
- `server/covers.py` (new): candidates per source, image proxy checks, choose / reset, automatic pass.
- `server/scanner.py`: `refresh_art` keeps chosen covers; `refresh_album_art` for one album.
- `server/metadata.py`: the cover pass runs after the album info pass.
- `server/database.py`: `u.album_covers` schema; album detail says where a chosen cover comes from (`cover_source`).
- `server/handler.py`: `GET /api/albums/<id>/covers?source=&q=`, `GET /api/covers/image?u=`,
  `POST /api/albums/<id>/cover`, `POST /api/albums/<id>/cover/reset`; cover pass progress in `/api/status`.
- `static/js/covers.js` (new), `static/js/album.js`, `static/index.html`, `static/styles.css`: the picker and the
  cover button.

## Verification
- `tests/test_covers.py`: allowed hosts, strict matching, folder candidates, a choice surviving rescans, reset, the
  automatic pass (only albums without art, files win later, not retried at once, MusicBrainz first) and the HTTP
  routes. Online sources are mocked.
- Screenshot test `cover picker` with made-up candidates (new `cover-picker.png`; the phone album page shows the button).
- Tried on a copy of the real library on a separate server: the picker shows the MusicBrainz cover for an album with
  no art, picking it updates the album, and the automatic pass fills covers in the background.

## Files modified
- `server/covers.py`, `server/scanner.py`, `server/metadata.py`, `server/database.py`, `server/handler.py`
- `static/js/covers.js`, `static/js/album.js`, `static/index.html`, `static/styles.css`
- `tests/test_covers.py`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, new and updated PNGs
- `CHANGES/2026-12-05_feat-cover-picker.md`
