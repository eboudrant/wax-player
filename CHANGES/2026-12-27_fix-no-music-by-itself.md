# Music does not begin by itself when a page is opened again

## Intent
A page that plays was cut off (the browser ended, the battery was empty), and music began by itself when it was opened again within the hour.
**Prompts summary:** opening wax-player is not pressing Play.

## Design
- The server decides at the first report after two minutes or more without one. The page has its track back at its place, paused, and Play goes on from there.
- **A page that played on by itself** while it could not reach the server goes on, also when it was told something meanwhile (the volume, another album) and hears of it only now.
  One that waits for data goes on when it was away for ten minutes at most, as after a restart of the server.
- **A Play that it was given while it was silent** counts: the two minutes begin anew with it.
- A page that is loaded again plays on, as before: that takes seconds, not minutes. After a goodbye and two minutes, only one that
  really sounds goes on: a client may have played on somewhere else meanwhile. What it reports is what its audio does.
- A page that is chosen as the device sends no report with that: the next one decides whether its own music goes on. The music of the device that
  played until then comes along, as always.
- What is pressed right after the page is there again comes after the pause, and counts.
- As before: when the last track that a page had ended while the server was away for more than two minutes, the music stays stopped.

## Changes
- `server/browser.py` (`sync`, `call`, `bye`, `_plays_on`), `server/player.py` (one constant has moved)

## Verification
- Tests in `tests/test_goes_on.py`: opened anew after 5, 30 and 50 minutes; loaded again; silent for a minute; played on, also into the next track; paused meanwhile; a command before it
  is there again, and at once after. Each part of the rule was taken out once, and a test failed each time.
- All the Python tests. Not tried in a real browser.

## Files modified
- `server/browser.py`, `server/player.py`, `tests/test_goes_on.py`
