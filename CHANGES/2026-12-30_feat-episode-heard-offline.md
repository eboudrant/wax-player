# How far one got in an episode, told later

## Intent
A client may play an episode while the server cannot be reached. The server then learns afterwards how far somebody got, so the page and every player
go on at that place.

Prompts summary: could podcasts be available offline? Build the server's part of it.

## Design
- One more kind of line for `POST /api/outbox`, `episode`: the place, played or not, and when. Each line counts once and the last word wins by time, as with
  likes and tags. What was played or said at home since stays.
- An episode has no name but its number, and a server that went back to a backup may give a number to another episode. So a line also says the podcast, the
  title and the date as the server gave them: the podcast has to agree, and the title or the date. A publisher may correct one of the two.
- Only for who follows the podcast. For anybody else the answer is the same as for an episode that is not there.
- While podcasts are switched off the line is refused with a reason of its own, `off`, and leaves no trace: the client keeps it and sends it again.
- `/api/hello` says `episode_lines` beside `podcasts`, so a client keeps its lines for a server that does not know them yet.
- No new table and no new request. Nothing looks different on the page.

## Changes
- The line `episode` in the outbox, on the server and in the demo's pretend server.

## Verification
- `python3 tools/run_tests.py episode_lines outbox podcast`, `node --test tests/demo.test.js tests/shared.test.js`: an invented podcast only.
- Not tried with a client that was really offline.

## Files modified
- `server/outbox.py`, `server/podcasts.py`, `server/hello.py`, `server/handler.py`, `demo/fake-api.js`, `CLAUDE.md`
- `tests/test_episode_lines.py` (new), `tests/demo.test.js`
