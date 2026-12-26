# "Go back" is answered before the restart

## Intent
**Go back** to the version before restarts the server at once. The answer to that very press could be cut short: going back went on, but the page
could show an error. The image's own test met it by chance.
**Prompts summary:** found by a failed check, corrected on its own.

## Design
When the server is told to stop, it first lets the commands (POST) that are being answered end, for one second at the most. Music and other long
answers are not waited for, and a command that takes longer is cut as before. So a stop by Docker takes no longer than it did, but for that second.

The launcher could have waited instead, but it is part of the image: servers that run would not have got it.

## Changes
- `server/handler.py`: `last_answers`, and a count of the commands that are being answered.
- `server.py`: asks it before it ends.

## Verification
- `tests/test_stop.py` starts the real server, has it stopped in the middle of an answer, and reads the answer. It fails without the change.
- All the Python tests pass.

## Files modified
- `server.py`, `server/handler.py`, `tests/test_stop.py`
