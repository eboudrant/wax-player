# feat: demo site with a fake collection and fake devices

**Date:** 2026-12-06
**Type:** Feature

## Intent

Let people try wax-player before installing it: a public demo with an invented collection and pretend devices.

### Prompts summary

1. Asked whether a demo site with a fake collection and fake devices is possible.
2. Agreed to the proposal: a static demo on GitHub Pages, built on the screenshot tests' fake data.

## Design

- **Static, on GitHub Pages**: no server to host, nothing public that could reach a real file system or device.
  A real server in a demo mode was ruled out: it needs hosting, its folder browser lists the host's folders, there is
  no login, and every visitor would change the same state.
- **The real UI, unchanged**: `static/` is published as is. A service worker (`demo/sw.js`) plays the server's part
  for every request the page makes: `/api/...` from the fake API, `/art/...` as generated covers, `/static/...` from
  the site's folder (Pages serves the project under `/wax-player/`, the UI asks for absolute paths). Everything else
  (Tailwind, fonts, icons) comes from its CDN.
- **Loader**: `index.html` installs the worker and reloads; from then on the worker answers the site's page with
  `app.html` (the UI plus a demo banner). `app.html` opened without the worker goes back to the loader, and the loader
  stops after two reloads, so a browser without service workers gets a message instead of a loop.
- **Fake API with state** (`demo/fake-api.js`): albums, tracks, likes, tags, play counts, two devices with a volume
  limit each, and a simulated player. The player has no audio: like a renderer that reports its position, its clock
  moves while "playing", finished tracks are counted and the next one starts, gapless. Queue commands follow the real
  rules (the playing track cannot be removed, previous restarts the track after 3 s). Library folders cannot be
  changed. The state is saved in the visitor's Cache Storage; the banner's Reset goes back to the start.
- **One set of fake data**: the data moved from `tests/screenshots/fixtures.js` to `demo/fake-data.js`, loaded with
  `require()` by the tests and `importScripts()` by the worker. The screenshots did not change.
- **Publishing**: `demo/build.py` assembles `_site/`; `pages.yml` builds and deploys it after each merge that changes
  `static/` or `demo/` (Pages source: GitHub Actions). The README links to the demo.

## Changes

### `demo/` (new)
- `fake-data.js` (moved from the screenshot fixtures), `fake-api.js`, `sw.js`, `index.html` (loader), `banner.js`, `build.py`.

### `tests/screenshots/fixtures.js`
- Uses `demo/fake-data.js`; the mock itself is unchanged.

### `tests/demo.test.js`, `tests/test_demo_build.py` (new)
- Fake API: playback clock and gapless advance, pause, end of queue, queue edits, likes, tags, volume limit, saved
  state and reset, track list sort and paging, search, errors. Build: files, loader, worker, banner.

### `.github/workflows/pages.yml` (new), `.github/workflows/ci.yml`
- Demo deployment; the JavaScript job also checks `demo/*.js` and runs `node --test tests/demo.test.js`.

### `README.md`, `CLAUDE.md`, `.gitignore`
- "Try the demo" link and a Demo site section; a reminder that new endpoints need the fake API; `_site/` ignored.

## Verification

- Built into a folder served at `http://localhost:8795/wax-player/` (the Pages path): the loader installed the worker
  and the app opened with covers, tags, the device and the player bar; no console errors.
- Played album 2: the track and position moved; a seek 2 s before the end moved on to track 2 by itself.
- A like and a tag survived a reload; Reset brought back the starting data.
- Phone viewport: the track list, the banner and the player bar fit.
- `node --test tests/demo.test.js` (5 tests), unit tests, ruff, bandit; screenshot tests pass against the existing
  images (fake data moved, nothing re-rendered).

## Files modified

- `demo/fake-data.js`
- `demo/fake-api.js`
- `demo/sw.js`
- `demo/index.html`
- `demo/banner.js`
- `demo/build.py`
- `tests/screenshots/fixtures.js`
- `tests/demo.test.js`
- `tests/test_demo_build.py`
- `.github/workflows/pages.yml`
- `.github/workflows/ci.yml`
- `README.md`
- `CLAUDE.md`
- `.gitignore`
- `CHANGES/2026-12-06_feat-demo-site.md`
