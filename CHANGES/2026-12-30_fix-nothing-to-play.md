# fix: Play in a browser with an empty queue says so

**Date:** 2026-12-30
**Type:** fix

## Intent
Prompts summary: Play with an empty queue, in a client that plays by itself, was answered as if music had started, and stopped a second later.

## Design
- A browser has only what is in its queue. When that is empty, Play is refused with "nothing to play" (409), the words an empty list of tracks gets
  already, and the browser is told nothing. Also after its music moved to another device: its last track was started again, without a queue.
- Other devices are asked as before: they may have music of their own.

## Changes
- `server/player.py`: `resume`

## Verification
- Two tests that failed before: a queue that was always empty, and one that went to another device

## Files modified
- `server/player.py`, `tests/test_browser.py`
