# Started with an old Python: say which one it needs

## Intent
**Prompts summary:** somebody who starts wax-player from the source with the Python that came with the computer (3.9 on many Macs) got an error of the code, with no word about the version.

## Design
- `server.py` looks at the version before anything else and says what it needs, what it is, and where that one lies: "wax-player needs Python 3.12 or later, and this is Python 3.9.6 (/usr/bin/python3)." Then how to get a
  newer one, as it does for a missing `ffmpeg`. It ends with 1.
- `server.py` itself stays readable for an old Python: a test reads it as 3.7 does.
- The number stands in `pyproject.toml` too: a test holds the two together.

## Changes
- `server.py`: `_right_python`

## Verification
- `tests/test_old_python.py`. Started by hand with a Mac's own 3.9.6, and with 3.14.

## Files modified
- `server.py`, `tests/test_old_python.py`
