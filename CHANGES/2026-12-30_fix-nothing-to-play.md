# fix: Play in a browser with an empty queue says so

**Date:** 2026-12-30
**Type:** fix

## Intent
Prompts summary: Play with an empty queue, in a client that plays by itself, was answered as if music had started, and stopped a second later.

## Design
- A browser has only what it was given. With nothing in its queue and nothing loaded, Play is refused with "nothing to play" (409), the words
  an empty list of tracks gets already, and the browser is told nothing. A track that is loaded goes on, also when it is no longer in the queue.
- Other devices are asked as before: they may have music of their own.

## Changes
- `server/player.py`: `resume`

## Verification
- A test that failed before, and one that a loaded track still goes on

## Files modified
- `server/player.py`, `tests/test_browser.py`
