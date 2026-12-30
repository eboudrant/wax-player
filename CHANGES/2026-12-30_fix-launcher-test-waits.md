# fix: a test of the launcher waits for the line it looks for

**Date:** 2026-12-30
**Type:** fix

## Intent
Prompts summary: `test_first_start_runs_the_image` was red once on GitHub, and green the next time. Find out why.

## Design
- A thread of the launcher copies the server's lines to the log. The server answers, and the test stopped it, before the first line was copied on a busy
  machine. The test waits for the line now, then stops.
- The launcher itself stays as it is: at a stop it does not wait for the last lines of the server. That is for the next Base.

## Changes
- `tests/test_launcher.py`

## Verification
- With the copy held back for 1.5 seconds the test failed each time as on GitHub, and passes now

## Files modified
- `tests/test_launcher.py`
