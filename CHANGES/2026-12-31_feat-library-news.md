# The open connection says when the library changed

## Intent
Prompts summary: a client had to ask every 15 seconds whether there is news of the library, and more often during a scan. The server should tell it.

## Design
- `library_turn` in `/api/player`, and so in `/api/events`: another number when the albums changed, when music began or ended to arrive, and after a
  start of the server. `scan`: the part of a scan that goes on, and how far it is; null when none does.
- A single change is told at once. While much happens, every five seconds at most, as each word has every client read the library again. The last
  change, and the beginning and end of a scan, are never left out.
- It stands in each look of each open connection, so it comes from memory and reads no table. It is the same for everybody, with or without a device.
- An addition to the API, `library_news` in `/api/hello`. The page goes on as before.

## Changes
- New `server/news.py`; `scanner.progress`. New covers found by a scan count as a change of the albums.

## Verification
- `tests/test_news.py`: one change, forty in ten seconds, a scan from its beginning to its end, music that arrives, a new start, over the open
  connection, and without a device. No table is read.

## Files modified
`server/news.py`, `server/scanner.py`, `server/handler.py`, `server/hello.py`, `demo/fake-api.js`, `shared/`, `CLAUDE.md`, `tests/test_news.py`,
`tests/test_door.py`
