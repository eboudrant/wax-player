# Nothing typed confirms nothing

## Intent
Prompts summary: an album whose files name no title could be moved to the trash folder without anything typed.

## Design
- The confirmation is refused when nothing was typed, whatever the album is called.
- A test's pretend player reads the whole question before it answers and closes: without that its answer was lost now and then.

## Verification
- `tests/test_trash.py`, `tests/test_upnp.py`.

## Files modified
`server/trash.py`, `tests/test_trash.py`, `tests/test_upnp.py`
