# Library statistics on the Stats page

## Intent
The owner: "on stats we have listening stats, that's great, I also want stats on the library, like size, count,
formats, etc...".

## Design
- The Stats page gets two tabs, Listening (as before, with its period buttons) and Library. The chosen tab is kept.
- `server/libstats.py`, `GET /api/stats/library`, computed from library.db and user.db (0.07 s for 16,000 tracks):
  - totals: size on disk, albums, tracks, artists, total length of the music, folders;
  - formats (from the file extension): tracks, share, size;
  - audio quality: hi-res (more than 16 bit or above 48 kHz), CD quality, lossy; lossless resolutions;
  - albums per decade, genres (multi-genre tags such as "Pop, Rock" split, case merged), artists with the most
    albums, albums added per year (by the date of the files);
  - the owner's data: liked albums and tracks, tagged albums, albums with info, never played, without a cover;
  - records: biggest albums by size, longest album, longest track; per folder tracks and size when there are several.
- Bars in the accent color, same tiles and rows as the listening stats; records open the album.

## Changes
- New `server/libstats.py`; `server/handler.py` route; `static/index.html` tabs; `static/js/stats.js` library view;
  `static/styles.css` tab and bar styles.

## Verification
- `tests/test_userdata.py`: library stats on the generated library (totals, formats, quality, resolutions, decades,
  artists, the owner's data, folders), quality rules, genre splitting.
- Checked on the real library through a separate test server (data copy): 453 GB, 1,338 albums, 16,244 tracks.
- Screenshot test "library stats" (mobile and desktop) with invented numbers; listening baselines updated for the tabs.

## Files modified
- `server/libstats.py`, `server/handler.py`, `static/index.html`, `static/js/stats.js`, `static/styles.css`
- `tests/test_userdata.py`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`,
  `tests/screenshots/{mobile,desktop}/stats*.png`, `CHANGES/2026-12-04_feat-library-stats.md`
