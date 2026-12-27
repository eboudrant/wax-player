# A client can tell that the server has playlists

## Intent
A client that finds no playlists must know whether there are none yet, or whether the server is too old to have any.
**Prompts summary:** say it in the answer that every client asks for first.

## Design
- `/api/hello` names `"playlists"` in `can`, as it does for everything that came later.
- Not to a client outside: the port there answers nothing of playlists yet, so it does not say that they are there. `HOME_ONLY` in `server/hello.py` is the list of such words; the word leaves it
  when the port answers.

## Changes
- `server/hello.py`, `server/handler.py`

## Verification
- A test asks at home and outside, and looks that the port outside does refuse playlists.
- All the Python tests.

## Files modified
- `server/hello.py`, `server/handler.py`, `tests/test_outside.py`
