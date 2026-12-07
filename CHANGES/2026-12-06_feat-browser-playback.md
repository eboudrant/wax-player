# feat: play in the browser

**Date:** 2026-12-06
**Type:** Feature

## Intent

Listen on the computer or phone in front of you, without a network player: at a desk, with headphones, or away from
home through the tunnel.

### Prompts summary

1. Asked whether wax-player could also play locally in the browser.
2. Asked why AIFF tracks would be converted to FLAC, then said no file should be converted.
3. Asked for a way to play AIFF without conversion.
4. Reported "not found" from another laptop: it was on the running server, still on the old Python code but reading
   the new page files from the folder.

## Design

- **The browser is a renderer** (`server/browser.py`): `BrowserDevice` answers the AVTransport and RenderingControl
  calls of the player engine, so the queue, gapless, Back into the history, play counts, the history, the statistics
  and incognito work unchanged. The page syncs about once a second (`POST /api/browser/sync`): it reports what it plays
  and gets what it should play. The device is the reference: every command bumps `cmd`, and a report from before the
  latest command is ignored, so a report in flight never undoes a Pause. A report about the next URL means the page
  moved on by itself (gapless). A page that stops syncing for 10 s is "not connected".
- **One device per browser** (id in localStorage), one playing tab (the one that chose it; another takes over when it
  is closed; a tab keeps its id across reloads, and a reload goes on from the same position). Other browsers are not
  listed to everyone: each page shows "This browser" first; another screen's browser shows only while it is selected.
- **Relative media URLs**, so the page fetches from the server it came from (LAN or tunnel).
- **The page** (`static/js/browser-player.js`): two audio elements, the next track preloaded and started on `ended`
  (almost gapless). Media Session for the lock screen and media keys. A browser that refuses to start audio without a
  click shows a message, and the next click starts it.
- **AIFF without conversion** (`static/js/pcm-player.js`): Chrome, Firefox and Edge do not play AIFF. The server sends
  the file unchanged; the page reads the AIFF header and the big-endian PCM samples itself (8, 16, 24, 32 bit, AIFF-C
  `sowt` and `fl32`) and plays them with Web Audio: Range requests from where playback starts, about a second per
  buffer, at most 8 s ahead. Safari plays AIFF natively. No transcoding, no copies on disk. A first version converted
  AIFF to cached FLAC copies with ffmpeg; it was removed at the owner's request.
- **Demo**: there are no music files, so choosing "This browser" says so.

## Changes

- `server/browser.py` (new): `BrowserDevice`, `register()`.
- `server/player.py`: relative URLs for a browser, a relative URL counts as ours.
- `server/handler.py`: `POST /api/browser/select`, `POST /api/browser/sync`.
- `server/renderers.py`: browsers are not listed to other pages, except the selected one.
- `static/js/browser-player.js`, `static/js/pcm-player.js` (new); `static/js/player.js`: "This browser" in the picker,
  the label and icon in the top bar, the position heard here; `static/index.html`: the scripts.
- `demo/fake-api.js`: the two routes; `tests/demo.test.js`.
- README, CLAUDE.md.

## Verification

- `tests/test_browser.py`: commands reach the page and its reports move the player, a report from before a command
  does not undo it, gapless and the recorded listen, one playing tab and a closed page not connected, other browsers
  not listed, files sent as they are.
- In Chrome against a test server on a copy of the library (port 8790, no network device, volume 0): a 24-bit AIFF
  album plays through the page's reader, its decoded samples are identical to ffmpeg's at the same point, seek, the
  move to the next track, pause and resume work; 16-bit AIFF and FLAC play; a reload mid-track comes back at the same
  position; listens are recorded with the browser's name.
- Unit tests (140), demo tests (11), ruff, bandit; screenshot tests updated (the device picker).

## Files modified

- `server/browser.py`, `server/player.py`, `server/handler.py`, `server/renderers.py`
- `static/js/browser-player.js`, `static/js/pcm-player.js`, `static/js/player.js`, `static/index.html`
- `demo/fake-api.js`, `tests/demo.test.js`, `tests/test_browser.py`
- `tests/screenshots/desktop/device-picker.png`, `tests/screenshots/mobile/device-picker.png`
- `README.md`, `CLAUDE.md`, `CHANGES/2026-12-06_feat-browser-playback.md`
