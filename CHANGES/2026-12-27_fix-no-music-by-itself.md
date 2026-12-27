# Music does not begin by itself when a page is opened again

## Intent
A page that plays was cut off (the browser ended, the battery was empty), and music began by itself when it was opened again within the hour.
**Prompts summary:** opening wax-player is not pressing Play.

## Design
- The server decides at the first report after two minutes or more without one. The page has its track back at its place, paused, and Play goes on from there.
- **A page that played on by itself** while it could not reach the server goes on: it reports the very track it was given, or the next one, with the last command it had. One that waits for data
  goes on when it was away for ten minutes at most, as after a restart of the server.
- A page that is loaded again plays on, as before: that takes seconds, not minutes. The goodbye of a page that closes does not count as silence, only the time since it was heard.
- What is pressed right after the page is there again comes after the pause, and counts.
- As before: when the last track that a page had ended while the server was away for more than two minutes, the music stays stopped.

## Changes
- `server/browser.py` (`sync`, `_plays_on`), `server/player.py` (one constant has moved)

## Verification
- Tests in `tests/test_goes_on.py`: opened anew after 5, 30 and 50 minutes; loaded again; silent for a minute; played on, also into the next track; paused meanwhile; a command at once after it.
  With the rule switched off, or always on, they fail.
- All the Python tests. Not tried in a real browser.

## Files modified
- `server/browser.py`, `server/player.py`, `tests/test_goes_on.py`
