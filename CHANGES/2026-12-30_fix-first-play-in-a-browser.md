# fix: Play works right after a browser is there

**Date:** 2026-12-30
**Type:** fix

## Intent
Prompts summary: a client that plays by itself pressed Play right after its first word to the server, and was told "no renderer selected".

## Design
- The player of a browser took its device at its own next step, up to a second after the answer to the browser's first sync. It takes it in that
  sync now, before the answer goes out. The same after a restart of the server.

## Changes
- `server/handler.py`: `_browser`

## Verification
- A test that failed before: the first sync, then music at once, for a new browser and for one whose queue was kept over a restart

## Files modified
- `server/handler.py`, `tests/test_goes_on.py`
