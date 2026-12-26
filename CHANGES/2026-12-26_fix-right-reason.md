# A device that has just gone is named as the reason

## Intent
A browser that found no place to play and then chose a device that had just disappeared was told that too many browsers play. The device was the reason.
**Prompts summary:** the small rest of "Home always keeps its share".

## Design
An error is answered with the state of the page's player. A browser without a place has none, so it gets the reason alone: a client could take a state
without a device for its own.

## Changes
- `server/handler.py`: the answer to a failed command, and to the sync of a browser without a place (as before).

## Verification
- A new test in `tests/test_access.py`, which fails without the change. All the Python tests pass.

## Files modified
- `server/handler.py`, `tests/test_access.py`
