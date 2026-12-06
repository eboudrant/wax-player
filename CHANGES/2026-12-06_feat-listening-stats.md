# feat: detailed listening statistics

**Date:** 2026-12-06
**Type:** Feature

## Intent

The second half of 0.2.0: very detailed statistics built on the listening history (#45), in the Listening tab of the
Stats page, on the demo site too.

### Prompts summary

1. Asked for very detailed play statistics and history for the next release.
2. Chose all four groups of statistics: listening over time, when you listen, what you listen to, skips and completion.
3. Asked for the demo site to be kept up to date with every change.

## Design

- **One computation over the listens** (`server/listenstats.py`, `GET /api/stats/listening?days=&tz=`). Time is
  seconds heard everywhere, so a skipped track weighs what was heard of it. Days and hours are the listener's: the
  browser sends its time zone offset in minutes.
- **Over time**: seconds and listens per local day; the page groups them by day, week (from Monday), month or year
  (Auto picks from the length of the period) and fills empty buckets. Busiest day, current and longest streak
  (consecutive days with listening), longest session (a pause over 30 minutes starts a new one).
- **When**: a weekday by hour grid of seconds heard, by the start of each listen.
- **What**: genres (the file tag, then the album's, then the first MusicBrainz genre from the album info), decades of
  the release, formats, audio quality (the Library tab's rule), the age of the album when it was played (same year,
  1 to 4 years, 5 to 19, 20 to 49, 50 or more), and the share of the library heard. Plays copied from before the
  history have no genre, year or format: they are taken from the library.
- **Skips and completion**: share of listens skipped, finished and stopped; average share of the track heard; most
  skipped tracks (two skips or more); albums played start to finish (every track finished, one after the other, three
  tracks or more).
- **Charts** (`static/js/stats.js`, following the dataviz rules): single-series columns in the primary color, 24 px
  wide at most, 4 px rounded top, square on the baseline, round axis ticks in minutes or hours, a 2 px gap; a
  sequential heatmap in one hue (surface to primary, 5 steps) with a Less/More key; a thin outcome bar with a legend,
  colors checked with the dataviz palette validator against the dark surface (yellow, blue, magenta: all checks
  pass); one tooltip for every mark (title and value, on hover or tap). New period: 12 months.
- **Demo**: `demo/fake-api.js` listeningStats computes the same thing in the browser. The demo history is now made of
  sessions at believable hours (evenings, weekend mornings and afternoons), often a whole album, sometimes a shuffle
  with skips, every day of the last week (a streak).

## Changes

- `server/listenstats.py` (new), `server/handler.py`: the endpoint.
- `static/js/stats.js`, `static/styles.css`, `static/index.html`: the charts, the 12 months period.
- `demo/fake-api.js`, `demo/demo-data.js`: the same statistics; history as sessions.
- `demo/fake-data.js`: `listenHistory()`, an invented history for the screenshots; `tests/screenshots/fixtures.js`
  mocks `/api/stats/listening` with the fake API over it.
- Tests: `tests/test_listenstats.py`, two tests in `tests/demo.test.js`, screenshots `stats-over-time`, `stats-when`,
  `stats-skips`.
- README features, CLAUDE.md code map.

## Verification

- Unit tests (133), ruff, bandit, `node --test tests/demo.test.js` (9), screenshot tests updated and looked at
  (desktop and mobile).
- On a copy of the live databases, on a second server (port 8790, no device, offline): 3 days, a 3 day streak, the
  longest session 29 tracks, one album played start to finish; the genre fallback brought Unknown from 88% to 29%. The
  live server and the Evo were not touched.

## Files modified

- `server/listenstats.py`, `server/handler.py`
- `static/js/stats.js`, `static/styles.css`, `static/index.html`
- `demo/fake-api.js`, `demo/demo-data.js`, `demo/fake-data.js`
- `tests/test_listenstats.py`, `tests/demo.test.js`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`,
  `tests/screenshots/{desktop,mobile}/stats*.png`
- `README.md`, `CLAUDE.md`
