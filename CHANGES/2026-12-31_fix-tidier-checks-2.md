# Tidier checks of a line in the log

**Date:** 2026-12-31
**Type:** fix

## Intent
Prompts summary: small faults found while the code is read again are corrected, each with a test.

## Design
- An error that nobody foresaw takes one short line in the log in place of a long one, and only so many lines a minute.

## Changes
- `DoorServer.handle_error`.

## Verification
- `tests/test_door.py`: new tests, which fail without the change.

## Files modified
- `server/door.py`, `tests/test_door.py`, `tests/test_signin.py`
