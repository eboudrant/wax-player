# Tidier checks of a line in the log

**Date:** 2026-12-31
**Type:** fix

## Intent
Prompts summary: small faults found while the code is read again are corrected, each with a test.

## Design
- An error that nobody foresaw takes one short line in the log in place of a long one, and only so many lines a minute.

## Changes
- `DoorServer.handle_error`, and the line about an answer that failed there. Errors have a limit of their own, so that nothing else hides them.

## Verification
- `tests/test_door.py`: new tests, which fail without the change.

## Files modified
- `server/door.py`, `server/handler.py`, `tests/test_door.py`, `tests/test_signin.py`
