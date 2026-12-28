# A tap in Up next names the track, not only its place

## Intent
**Prompts summary:** tracks taken out of Up next quickly, or while another device changes the queue: the one that was tapped must go, no other.

## Design
- `/api/player/queue/remove`, `move` and `jump` take `entry` too: the number of the line, which `/api/player/queue` gives already and which stays the same for as long as the track is in the queue. The server finds the track
  wherever it is by now. When it is gone it says so, and nothing else is touched.
- `move` keeps `pos` and `to`: with a number, the track goes as many places up or down as from one to the other, and never past the one that plays: it would be
  skipped, or heard again.
- **Only an addition.** A client that sends no number is served as before. `"queue_entries"` in `can` of `/api/hello` says that the server knows it; an older server ignores the number.
- The page sends it. For music that another wax-player plays here, it is passed on. Both count their lines from 1, so the other one's are shown
  under numbers of their own, as its tracks are: a tap from before the music changed hands never meets a line of the wrong queue.

## Changes
- `server/player.py` (`_place`), `handler.py`, `otherserver.py`, `hello.py`; `static/js/player.js`; `demo/fake-api.js`

## Verification
- `tests/test_queue_cases.py`: the queue changed elsewhere between the look and the tap; `tests/demo.test.js` the same on the demo's API; `tests/test_otherserver.py`.

## Files modified
- the files above
