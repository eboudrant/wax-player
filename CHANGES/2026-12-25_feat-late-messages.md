# Likes, tags and listens that a client tells later

## Intent
A client may play, like and tag while the server cannot be reached. When the server answers again, the client sends what happened, and it counts as if it had been said
at once: in the history, the plays, the likes and the tags. This is the second of two steps; the first kept the data it needs.
**Prompts summary:** build the server's part for likes, tags and plays made away: the data first, then the route.

## Design
- One route, `POST /api/outbox`: up to 100 lines, each a listen, a like or a tag, with an id that the client gives it. The answer says for each line: taken, known, older
  or refused, and why. One bad line does not hold up the others.
- Each line counts once. Its id is written together with what it changes, in the same file, so a line sent again after a lost answer is known.
- After a backup is put back the server no longer knows the last line the client had an answer for, and asks for what the client kept.
- The last word wins, by the time it was said and not by the time it arrives: what was changed at home since stays.
- A client's clock is corrected by the difference with the server's, and nothing is later than now. Lines whose times cannot be right keep the order they were sent in.
- An album or a track that has moved is found by the name it had, and the client hears the new one,
  also when something else has the old name now. An album that has become a disc of a set:
  what was said before the set was made is the disc's, and the set takes it over as it did when it was made; what was said since is the set's. The same the other way round for a set taken apart. Not told apart: a disc that
  joined a set later than the set was made, and a set taken apart and then brought back; there a late like may go to the whole set.
  Nor a like of one disc told after its set was made and taken apart again (the other disc may have it too), and a like of a set whose discs are in another set since (that one does not show it).
- The server decides what counts as a play, with the same rule as for what it plays itself.
- What a removed person did is refused, never given to another.
- If the server's own clock was ahead for a while, late listens stand below what was played then, until that time has passed.
- Anyone in the house may send lines, as they may like and tag. `can` in `/api/hello` says `outbox`.

## Changes
- `server/outbox.py`: the route's work, and the table of the ids. `server/userdata.py` (`like_at`, `tag_at`), `server/history.py` (`add_listen`), `server/albumsets.py` (`disc_changed`).
- The demo's pretend server answers it too; the shape of the answer is in `shared/api.json`.

## Verification
- `tests/test_outbox.py`: the same request twice, four at once, a failure half way, a backup put back and all sent again, like and unlike in both orders, a tag taken away
  at home meanwhile, a full album, a removed person, clocks ahead, behind and never set, a folder moved before and after the line, there and back, a split album, a disc
  of a set, another album with the old name, lines that make no sense.
- All the Python and JavaScript tests, ruff and bandit.

## Files modified
- `server/outbox.py` (new), `server/userdata.py`, `server/history.py`, `server/albumsets.py`, `server/player.py`, `server/database.py`, `server/handler.py`, `server/admins.py`, `server/hello.py`
- `demo/fake-api.js`, `shared/api.json`, `shared/README.md`, `CLAUDE.md`
- `tests/test_outbox.py` (new), `tests/test_shared.py`, `tests/test_admins.py`, `tests/shared.test.js`
