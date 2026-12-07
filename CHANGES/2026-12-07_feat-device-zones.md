# feat: a queue per device, each browser plays for itself

**Date:** 2026-12-07
**Type:** Feature

## Intent

A browser playing for itself ("This browser") was visible and controllable from every other browser, and every page
shared one queue and one device: choosing a device on the phone changed it for the laptop. Now each device has its
own queue and each browser chooses its own device (like Roon zones), and a browser playing for itself is seen only
there. A setting keeps the old way (one queue that follows you, like Spotify).

### Prompts summary

1. The local browser device must be local only, visible from that browser; another browser can play on its own.
2. Asked how other players handle it, then chose the Roon model with private browsers.
3. Asked for a setting: Spotify queue vs Roon queue.

## Design

- **Zones** (`server/player.py`): one `Player` per device udn, created on first use, each with its poll thread and its
  queue file (`data/queues/<hash>.json`, with the udn inside). At startup the zones of network devices that had a
  queue come back; a browser's zone comes back with its page's first sync. The old `data/queue.json` becomes the queue
  of the saved device.
- **Which zone a request is about**: the page sends `X-Wax-Client` (its browser id) and `X-Wax-Zone` (the device it
  chose, kept in localStorage `wp.zone`); images use `?zone=`. A `browser:<id>` zone is accepted only from that
  browser; an unknown device falls back to the last network device chosen. Without the headers (old pages, curl):
  that same default.
- **Choosing a device** (`player.choose`): in "device" mode, music that plays goes along (`transfer`: Stop on the old
  device, the new one plays the same track and seeks), unless the new device is already playing anything (both go on;
  the page says so). A paused queue stays on its device. In "shared" mode the queue always moves, as before.
  `Player.select()` now uses the same hand-over and take-over steps.
- **Listing**: a browser device is listed only on its own page; in "shared" mode also on the others while it is the
  current device (as before).
- **The page**: every player request names its device; answers about a device the page has left since are dropped,
  and an answer about another device (a fallback) becomes the page's device. The page keeps playing in the browser
  while it shows another device if the music there was playing; lock screen and media keys control the browser's own
  device.
- **Incognito** stays one setting for every device.
- **Setting**: Settings > Devices > Queue, `POST /api/settings/queue_mode`; going to "shared" makes the device of the
  page that changes it the current one for all. Default: "device".
- Demo: per-device queues and the setting in `demo/fake-api.js` (one page, so only the device shown can play).

## Changes

- `server/player.py`: zones, `queue_mode`, `zone_for`, `choose`, `transfer`, queue files per device, `start()`;
  `select()` on `_hand_over` / `_take_over`; `zone` in the state; incognito for every zone.
- `server/handler.py`: requests resolved to their zone; `/api/settings/queue_mode`.
- `server/renderers.py`: `status()` per page.
- `server.py`: `player.start()`.
- `static/js/api.js` (browser id, device choice, headers), `player.js`, `browser-player.js`, `history.js`,
  `settings.js`, `index.html`.
- `demo/fake-api.js`, `demo/fake-data.js`, screenshot fixtures and the settings screenshots.

## Verification

- New `tests/test_zones.py` (8 tests: two browsers each with its own queue, music going along, a busy device keeping
  its music, a paused queue staying, shared mode, incognito, queue files and the old file, the HTTP headers); the
  browser listing test updated. All 152 unit tests, 13 demo tests, ruff, bandit, screenshot tests.
- In the app, on a test server on another port (network devices filtered out, a copy of the data): this browser
  playing while a second simulated browser could neither see nor read it and played its own album; the setting
  switched to shared and back; after a restart the browser came back on its own device with its queue.

## Files modified

- `server/player.py`, `server/handler.py`, `server/renderers.py`, `server.py`
- `static/index.html`, `static/js/api.js`, `static/js/player.js`, `static/js/browser-player.js`, `static/js/history.js`,
  `static/js/settings.js`
- `demo/fake-api.js`, `demo/fake-data.js`
- `tests/test_zones.py`, `tests/test_browser.py`, `tests/demo.test.js`, `tests/screenshots/fixtures.js`,
  `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/settings.png`
- `README.md`, `CLAUDE.md`, `CHANGES/2026-12-07_feat-device-zones.md`
