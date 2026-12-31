# The saved server log has the time in its name

## Intent
Prompts summary: "add the timestamp in file name". Two logs saved on one day had the same name.

## Design
`wax-player-log-2026-12-31-1323.txt`: the day and the time of the server, which the lines in it have too. No colon, as some systems refuse one.

## Changes
- The name that `GET /api/log/file` gives.

## Verification
- `tests/test_serverlog.py`.

## Files modified
`server/handler.py`, `tests/test_serverlog.py`
