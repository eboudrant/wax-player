# fix: a browser in the background stays connected

**Date:** 2026-12-07
**Type:** Fix

## Intent

"Chrome on Mac is not open" showed up now and then while the page was open.

### Prompts summary

1. Reported the message "Chrome on Mac isn't open..." showing up sometimes.
2. Said the page was open and playing when it happened.

## Design

- The server took a browser for gone after 10 s without a sync. Chrome slows down the timers of background tabs, down
  to once a minute for a tab hidden a while (and not playing sound): a paused tab in the background missed it.
- Now 120 s. A closed page is still known at once: the playing page sends `POST /api/browser/bye` when it goes away
  (`pagehide`, a `keepalive` fetch), and only the playing tab's goodbye counts. A reload says goodbye and syncs again
  right after.
- A page that comes back to the front (or out of the back/forward cache) syncs at once.
- **The page was open and playing**: then the syncs themselves stalled. A sync had no time limit, and the next one
  waited for it, so one request that never got an answer stopped them all. A likely way to get there: Chrome allows 6
  connections to a server for all its tabs together, and the page held one for the playing track and another for the
  whole next track, preloaded at once. Now a sync gives up after 5 s and the next one goes out as usual, and the next
  track is fetched only in the last 30 s of the current one (or at once when the current one ends sooner than that).
- The server log says when a browser is taken as closed, and why (closed page, or how long without a sync).
- The message now reads "... is not answering: is wax-player still open in that browser?".
- Demo: the new route.

## Changes

- `server/browser.py`: `STALE`, `bye()`, the message. `server/handler.py`: the route.
- `static/js/browser-player.js`: `pagehide`, `pageshow`, `visibilitychange`; syncs limited to 5 s; `loadNextSoon()`.
- `demo/fake-api.js`, `tests/demo.test.js`, `tests/test_browser.py`.

## Verification

- `tests/test_browser.py`: a tab silent for 65 s stays connected; another tab's goodbye is ignored; the playing tab's
  goodbye disconnects at once; the next sync reconnects.
- In Chrome on a test server (copy of the library, no network device, volume 0): a FLAC album, a seek 40 s then 20 s
  before the end: the next track is fetched then, and the page moves on to it by itself.

## Files modified

- `server/browser.py`, `server/handler.py`, `static/js/browser-player.js`
- `demo/fake-api.js`, `tests/demo.test.js`, `tests/test_browser.py`
- `CHANGES/2026-12-07_fix-browser-stays-connected.md`
