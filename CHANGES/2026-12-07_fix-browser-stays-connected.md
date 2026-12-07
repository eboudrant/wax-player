# fix: a browser in the background stays connected

**Date:** 2026-12-07
**Type:** Fix

## Intent

"Chrome on Mac is not open" showed up now and then while the page was open.

### Prompts summary

1. Reported the message "Chrome on Mac isn't open..." showing up sometimes.

## Design

- The server took a browser for gone after 10 s without a sync. Chrome slows down the timers of background tabs, down
  to once a minute for a tab hidden a while (and not playing sound): a paused tab in the background missed it.
- Now 120 s. A closed page is still known at once: the playing page sends `POST /api/browser/bye` when it goes away
  (`pagehide`, a `keepalive` fetch), and only the playing tab's goodbye counts. A reload says goodbye and syncs again
  right after.
- A page that comes back to the front (or out of the back/forward cache) syncs at once.
- The message now reads "... is not answering: is wax-player still open in that browser?".
- Demo: the new route.

## Changes

- `server/browser.py`: `STALE`, `bye()`, the message. `server/handler.py`: the route.
- `static/js/browser-player.js`: `pagehide`, `pageshow`, `visibilitychange`.
- `demo/fake-api.js`, `tests/demo.test.js`, `tests/test_browser.py`.

## Verification

- `tests/test_browser.py`: a tab silent for 65 s stays connected; another tab's goodbye is ignored; the playing tab's
  goodbye disconnects at once; the next sync reconnects.

## Files modified

- `server/browser.py`, `server/handler.py`, `static/js/browser-player.js`
- `demo/fake-api.js`, `tests/demo.test.js`, `tests/test_browser.py`
- `CHANGES/2026-12-07_fix-browser-stays-connected.md`
