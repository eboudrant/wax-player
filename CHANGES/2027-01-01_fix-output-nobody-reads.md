# A server whose output nobody reads goes on

## Intent
Prompts summary: when the server's output can't be written (its reader is gone, the disk is full), requests were no longer answered, or the server stopped.

## Design
- A line that can't be written to stdout or stderr is dropped there. The day's log file still has it, and the request goes on.

## Verification
- `tests/test_serverlog.py`. Tested on Linux with the output on `/dev/full` and on a closed pipe.

## Files modified
`server/serverlog.py`, `tests/test_serverlog.py`
