# The open connection says when the library changed

## Intent
Prompts summary: a client had to ask every 15 seconds whether there is news of the library, and more often during a scan. The server should tell it.

## Design
- `library_turn` in `/api/player`, and so in `/api/events`: another number when the albums or their covers changed, when music began or ended to arrive, and after a
  start of the server. `scan`: the part of a scan that goes on, and how far it is; null when none does.
- A single change is told at once. While much happens, every five seconds at most, as each word has every client read the library again. The last
  change, and the beginning and end of a scan, are never left out. The covers that a scan makes are told at its end,
  those that a search finds by itself once a minute, one that somebody chooses at once. The page's own number, `regrouped`, goes with it.
- `choices_turn`: another number when something changed that `/api/status` says of the request's profile or of the server: its theme, its meters' look,
  its cover colours, the profiles, whether there is a PIN, or whether podcasts are on. What one person chose for themselves gives nobody else another number.
- The numbers are made with a key of each start, so nothing can be worked out from them.
- It stands in each look of each open connection, so it comes from memory and reads no table. The library's is the same for everybody, with or without a device.
- An addition to the API, `library_news` in `/api/hello`. The page goes on as before.

## Changes
- New `server/news.py`; `scanner.progress`. Every cover that is another one now is counted where it is written.

## Verification
- `tests/test_news.py`: one change, forty in ten seconds, a scan from its beginning to its end, music that arrives, a new start, over the open
  connection, and without a device; choices of three people, each told to those they concern. No table is read, and the settings once for a change.

## Files modified
`server/news.py`, `server/scanner.py`, `server/covers.py`, `server/albumsets.py`, `server/handler.py`, `server/hello.py`, `server/renderers.py`, `server/profiles.py`, `server/admins.py`, `demo/fake-api.js`, `shared/`, `CLAUDE.md`, `tests/test_news.py`,
`tests/test_door.py`, `tests/test_profiles.py`, `tests/test_admins.py`,
`tests/test_covers.py`, `tests/test_albumsets.py`
