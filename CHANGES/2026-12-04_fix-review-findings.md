# Code review: bug fixes, UX fixes, small optimizations, missing tests

## Intent
The owner asked for a careful review of all the code, looking for bugs, UX problems, optimizations and missing tests.
Prompt summary: "re-review carefully all code and look for bugs, ux problems, optimisation, test missing test coverage".

## Design
Every server and frontend file was read. Fixed here, each with a test where it can be tested:

Bugs
- Stopping playback on the device itself (its remote, the StreamMagic app) mid-track made wax-player start the next
  track: the "renderer stopped without chaining" fallback now only fires near the end of a track (5 s margin) and
  otherwise stays stopped.
- A renderer found again at a new address (DHCP lease, reboot) was never followed: the player kept the old address
  until the device was selected again. The poll loop now takes the registry's current device for the same UDN.
- The progress bar used the previous track's length for a moment after a skip (duration not reset on a new start).
- A damaged `data/queue.json` (bad index) crashed the player at startup.
- "Refresh info" that failed on a network error replaced an editorial found earlier with an error.
- Track search results always showed an empty heart (the liked flag was not returned).
- An exception in a route dropped the connection without an answer; it now answers 500 with the message.
- HEAD on JSON routes sent a body.
- The SSDP listener spun a core if its socket broke; a folder image deleted during a scan could fail the scan.

Security
- POST requests must be JSON (`Content-Type: application/json`), else 415. Any web page could otherwise send a
  "simple" cross-site POST to the LAN server (skip tracks, add folders, start scans); a JSON body needs a CORS
  preflight, which is never allowed.

UX (frontend)
- Opening Up next over an album page and closing it unlocked the page behind the album, and closing the album then
  lost the library scroll position. Modals now stack: the scroll lock and Escape apply to the top one only.
- Left/right arrows in the tag field (or on the seek bar) paged to another album.
- Paging albums quickly could show an older album last (responses out of order).
- Clearing the search box while a search was in flight brought the results back.
- "Show all tracks" broke on a search containing a backslash.

Optimizations
- The hourly rescan of an unchanged library no longer regroups albums nor rebuilds the search index, and the browser
  no longer redraws the whole cover wall when the album list did not change.
- A background browser tab polls the player every 15 s instead of every second.

Noted, not changed: `/api/fs` can list any folder the server can read (needed by the folder picker; to restrict
when remote access with auth is added), and the player holds its lock during some renderer calls (5 s timeout).

## Changes
- `server/player.py`, `server/handler.py`, `server/metadata.py`, `server/database.py`, `server/scanner.py`,
  `server/art.py`, `server/upnp/ssdp.py`
- `static/js/modal.js`, `static/js/album.js`, `static/js/search.js`, `static/js/player.js`, `static/js/library.js`

## Verification
- New `tests/test_player_logic.py` (scripted renderer: end of track moves on, stop on the device stays stopped,
  duration reset, renderer at a new address, damaged queue file) and `tests/test_upnp.py` (time formats, DIDL-Lite
  escaping, DTD refused, SOAP faults, SSDP headers, renderer filter).
- New tests in `test_library.py` (JSON-only POSTs, 500 on a route error, HEAD without body, unchanged rescan keeps
  the search index), `test_metadata.py` (failed refresh keeps the editorial), `test_userdata.py` (liked in search).
- 66 Python tests pass; screenshot tests unchanged and passing.
- In the browser on the local server: queue over album keeps the page position, Escape closes only the queue,
  arrows in the tag field stay in the field, a text/plain POST gets 415.

## Files modified
- the server and frontend files above, `tests/test_player_logic.py`, `tests/test_upnp.py`, `tests/test_library.py`,
  `tests/test_metadata.py`, `tests/test_userdata.py`, `CHANGES/2026-12-04_fix-review-findings.md`
