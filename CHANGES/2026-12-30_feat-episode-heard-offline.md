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
- A place got to elsewhere is not put back by a player that still holds the episode. Play on one that is paused, or whose device slept, goes on at the later
  place. After "played" was said elsewhere it goes on where it is, and what is heard from there is kept.
- A place is dated by when the device said it, not by when it was written: a page or a device that went silent is no longer the last word minutes later.
- Play pressed on the device itself still goes on where the device was.

## Changes
- The line `episode` in the outbox, on the server and in the demo's pretend server.
- The player looks for a later place before it goes on with an episode.

## Verification
- `python3 tools/run_tests.py episode_lines outbox podcast`, `node --test tests/demo.test.js tests/shared.test.js`: an invented podcast only.
- The tests of a paused, a slept and a silent player fail with the player as it was.
- Not tried with a client that was really offline.

## Files modified
- `server/outbox.py`, `server/podcasts.py`, `server/hello.py`, `server/handler.py`, `server/player.py`, `server/podcastfeed.py`, `shared/README.md`, `demo/fake-api.js`, `CLAUDE.md`
- `tests/test_episode_lines.py` (new), `tests/test_podcast_play.py`, `tests/demo.test.js`
