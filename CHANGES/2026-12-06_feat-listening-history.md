# feat: detailed listening history, resume, and Back and Forward through the timeline

**Date:** 2026-12-06
**Type:** Feature

## Intent

Keep a detailed history of everything played, show it as the past half of the queue drawer, resume where playback
stopped, and let Back and Forward walk the whole timeline. First of two PRs for 0.2.0 (the second adds the stats).

### Prompts summary

1. Asked for very detailed play statistics and history; the history a tab of the queue drawer (history = past,
   queue = future); remember where playback last stopped; Back and Forward to move along the timeline.
2. Chose: resume where it stopped, and log every listen in detail; Back goes into the history past the start of the
   queue; all four groups of statistics (next PR).
3. Asked for the disk size (about 5 MB a year of regular listening) and a maximum size for the history in Settings.
4. Asked to see the play count per track and the time listened per album, and to keep the demo site up to date.
5. Asked for a careful review before shipping.

## Design

- **One row per listen** (`u.listens` in `data/user.db`, `server/history.py`): track path and album key, title,
  artist, album, genre, year and format copied (the history survives renamed files, and the statistics can group by
  what was heard), duration, start and end time, the position where it stopped, seconds actually heard, outcome
  (finished, skipped, stopped, or playing for the open row), whether it counted as a play, and the device.
- **Recording** (`server/player.py`): a row opens when a track starts playing from our queue and is saved every 30 s
  and when playback pauses, so a crash or restart keeps it (rows left open become "stopped" at the next start). It
  closes as finished when it was within 5 s of the end, skipped when another track starts (only once the renderer
  accepted it), stopped on Stop, after a 30 minute pause, when another source takes over, or when the device goes.
  The "plays" table and its rule (half the track or 4 minutes) are unchanged; `counted` marks the listens that are plays.
- **Existing plays** are copied once into the history (`PRAGMA u.user_version` marks the copy as done), each as a
  finished listen that started when it counted minus the counting threshold.
- **Passing through is not a listen**: a track skipped after less than 5 s heard (Back or Next pressed quickly)
  is not kept, so walking the timeline does not fill the history.
- **Resume**: Play on a stopped queue continues the track where its last listen stopped (10 s or more in, 10 s or more
  before the end). The seek waits until the renderer reports the new track playing (the transport is set to
  TRANSITIONING on every start, so a seek never hits the previous track).
- **Timeline**: Back restarts a track more than 3 s in, then plays the previous queue entry; at the start of the
  queue it takes the previous listen from the history (skipping repeats of the current track), puts it at the front
  of the queue and plays it, one listen further back on each press. Forward comes back towards the queue. Back never
  takes over the device while it plays another source.
- **Drawer**: two tabs, History (past) and Up next (future). Up next no longer shows played entries, and nothing can
  be moved above the current track. History lists listens newest first, grouped by day, with time, how it ended
  (played, skipped at, stopped at x / length) and an icon; tapping plays the track now and the queue goes on; a
  stopped listen has a Resume button; more loads while scrolling; it refreshes when the track changes.
- **Size**: about 360 bytes per listen with its indexes, so about 5 MB a year of regular listening. Settings shows the
  number of listens, since when, and the size, and has a limit (no limit, 10, 25, 50, 100 or 250 MB); above it the
  oldest listens are removed (after a confirmation in the UI); play counts stay.
- **Album page**: each track shows its play count ("5 plays"; "5×" on phones) with the time listened in its tooltip;
  the album shows its total time listened.
- **Demo**: the fake API records listens with their outcome, serves the History tab, Back into history, resume,
  playing from history, the size limit and the time listened; the seeded history has finished, skipped and stopped
  listens.

## Changes

### `server/history.py` (new), `server/database.py`, `server/userdata.py`
- The listens table, its setup and one-time copy of plays, paging, resume points, size limit; album key moves.

### `server/player.py`
- Listen tracking, resume, Back into history, play from history.

### `server/handler.py`
- `GET /api/history`, `POST /api/history/<id>/play`, `GET /api/history/usage`, `POST /api/history/limit`; time
  listened in album details.

### `static/js/history.js` (new), `static/js/player.js`, `static/js/settings.js`, `static/js/album.js`, `static/index.html`, `static/styles.css`
- Drawer tabs and History, Up next without the past, history size in Settings, plays and time listened on album pages.

### `demo/fake-api.js`, `demo/demo-data.js`, `demo/fake-data.js`, `tests/screenshots/fixtures.js`
- History in the demo and in the screenshot mock.

### Tests
- `tests/test_history.py`: outcomes, saving while playing and after a restart, long pauses, resume, Back into
  history and Forward, play from history, size limit, the one-time copy, paging, a refused skip, Back during another source.
- `tests/demo.test.js`: the demo's history, timeline, resume, time listened and size limit.
- Screenshots: History tab (new), Up next and album pages updated.

### `README.md`, `CLAUDE.md`
- Features and code map.

## Verification

- Unit tests (127), ruff, bandit, JavaScript checks, `node --test tests/demo.test.js`, screenshot tests.
- Code review of the change: five issues found and fixed (Move up into the hidden past, a refused skip closing the
  listen, Back taking over another source, demo listen ids, a dropped history reload), plus five found earlier
  (resume seek racing the previous track, the copy running twice, the paused position not saved, a lookup every
  second for a removed track, the size warning parsing displayed text).
- Live server (databases backed up first): the 83 existing plays were copied; the first copy dated long tracks too
  early (start = time counted minus the whole length), fixed and copied again; the History tab lists them by day in
  the right order; the Evo, paused, was not touched.

- On the Evo (live server): a track skipped at 0:14 was recorded as skipped; Stop recorded "stopped at 0:43" and Play
  resumed from there; a one-track queue and three quick Back presses walked the last three listens in reverse
  (Collective Mode, Riddim I Like, Memory War) and Forward came back. It also showed each quick press leaving a
  "skipped at 0:01" row, hence the 5 s rule. A negative interval (the clock set back) no longer counts as listening.
  The volume was never changed; the Evo was left paused.

## Files modified

- `server/history.py`
- `server/player.py`
- `server/database.py`
- `server/userdata.py`
- `server/handler.py`
- `static/js/history.js`
- `static/js/player.js`
- `static/js/settings.js`
- `static/js/album.js`
- `static/index.html`
- `static/styles.css`
- `demo/fake-api.js`
- `demo/demo-data.js`
- `demo/fake-data.js`
- `tests/test_history.py`
- `tests/demo.test.js`
- `tests/screenshots/fixtures.js`
- `tests/screenshots/views.spec.js`
- `tests/screenshots/{mobile,desktop}/*.png`
- `README.md`
- `CLAUDE.md`
- `CHANGES/2026-12-06_feat-listening-history.md`
