# Record labels in the API

## Intent
The library is to be filtered by record label. The server has known the labels since 26.38.0 and told nobody. Prompts summary: the server's part
first, only additions to the API; where the filter stands on the page comes later, with a picture.

## Design
- `GET /api/labels`: every label with its number of albums and which ones, those with the most first. One answer is enough to show a list, search in it and
  filter the wall, as with genres.
- An album's page says its labels, the first one first.
- Names that differ only in capitals, accents or "Records" at the end are one label. MusicBrainz keeps some names twice, one for each company that had it. Country branches stay apart.
- While the server looks for labels, `/api/status` says for how many of the albums that is done.
- A set has the labels of its discs, unless it has its own.
- Signed in from outside, the list is there as genres and tags are.

## Changes
- `server/labels.py`: `listing`, `named`, `one`. `"labels"` in `/api/hello`.
- The demo's pretend server answers the same, with invented labels.

## Verification
- `tests/test_labels.py`: the list, names written in other ways, another match, sets.
- `tests/test_shared.py` holds the answers against `shared/api.json`.
- On a library of 1300 albums the list takes 40 ms on a desktop computer.

## Files modified
- `server/labels.py`, `server/database.py`, `server/handler.py`, `server/hello.py`, `server/door.py`
- `demo/fake-data.js`, `demo/demo-data.js`, `demo/fake-api.js`, `shared/`, `CLAUDE.md`
- `tests/test_labels.py`, `tests/test_shared.py`, `tests/test_outside.py`, `tests/test_requests.py`, `tests/demo.test.js`
