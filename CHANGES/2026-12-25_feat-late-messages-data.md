# The data for what a client tells later

## Intent
A client may play, like and tag while the server cannot be reached, and tell it later. This is the first of two steps: what the server must know for that. Nothing new
to see yet.
**Prompts summary:** build the server's part for likes, tags and plays made away; an older `user.db` must come through with nothing lost.

## Design
- When each like and tag was last changed is kept, on or off (`u.last_changes`): an unlike leaves no row among the likes. What is liked and tagged stays in the tables it was in.
- The history goes by the time a listen began (`listens.began`), not by the order the rows were written in. `started_at` cannot say it: for a track that went on at minute
  30 it is 30 minutes too early. The listens of today get a time that keeps their order, also around a clock that was wrong for a while. What plays from now on is never
  put before what is there already, so a wrong clock changes no order and the size limit does not take the newest.
- What a moved track or album was called is kept for a year (`u.old_names`), written where every move goes through.
- A page or a client that plays and goes silent: the server takes it as playing for two minutes more, and counted that time as heard. Now only what it said counts, and
  after a silence no more than its position has moved on. A track that ended in the silence is counted to its end, and a pause after one counts what was heard before it.
- No table is rewritten: one new column and two new tables, so an older version still reads the file after "Go back", and what it writes then is filled in at the next update.

## Changes
- `server/userdata.py`: the two tables, written by likes, tags and moves.
- `server/history.py`: `began`; the history's pages, Back, the resume point and the size limit go by it.
- `server/player.py`: the seconds of a silent page.
- `server/spelling.py`, `server/profiles.py`: the new table follows accents, and goes with a removed profile.

## Verification
- A `user.db` made by the released 26.17.0 with invented data (3 people, 30,000 listens, a clock that ran ahead), opened by this version: every row and column of before is
  there and the same; the history, the resume points and Back are the same for each person. Then opened by 26.17.0 again, 40 more listens there, and forward: all there, in order, also one that went
  on part way through its track.
- `tests/test_late_data.py`: that, also stopped half way; the order with late listens; likes and tags; moves there and back; a client that goes silent, also over the end of a track.
- All the Python and JavaScript tests, ruff and bandit.

## Files modified
- `server/userdata.py`, `server/history.py`, `server/player.py`, `server/spelling.py`, `server/profiles.py`, `server/database.py`
- `tests/test_late_data.py`, `CLAUDE.md`
