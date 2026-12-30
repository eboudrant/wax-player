# fix: Play works right after a browser is there

**Date:** 2026-12-30
**Type:** fix

## Intent
Prompts summary: a client that plays by itself pressed Play right after its first word to the server, and was told "no renderer selected".

## Design
- The player of a browser took its device at its own next step, up to a second after the answer to the browser's first sync. It takes it in that
  sync now, before the answer goes out. The same after a restart of the server.
- A browser that comes back after its device was forgotten: Play said for a moment that it was not answering. The player follows the new device in
  that sync too, and Play gives it the track again, from where it was: it holds none.

## Changes
- `server/player.py`: `follow`, taken out of `_step`; `resume`
- `server/handler.py`: `_browser` asks for it

## Verification
- A test that failed before: a sync, then music at once, for a new browser, one whose queue was kept over a restart, and one that comes back

## Files modified
- `server/handler.py`, `server/player.py`, `tests/test_goes_on.py`
