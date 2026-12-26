# Pause and Play said twice, or a moment too early, are no error

## Intent
A client that paused and played was told "HTTP Error 400", more than once.
**Prompts summary:** find why play and pause give an error 400, and mend it: our music is driven by UPnP, a repeated command does nothing, a pause that is needed is never left out.

## Design
A streamer has two APIs: UPnP, which our music comes by, and its own, which the server uses for another source (radio, an input). Around a pause or a play the two can
disagree for a moment. The server then took its own paused track for another source, and the next command went to the device's own API, which can refuse it.
- Another source over our paused track counts once it has been there for 3 seconds. An input switched on over a paused track shows that much later.
- The file of a wax-player is driven by UPnP, also one that is no longer in the queue, or another server's that does not answer.
- Pause for what is paused and Play for what plays: nothing is sent. Only when the device, asked at that moment, says so itself: what the server saw last can be old.
- A command that the device refuses is no error when the device is as wanted all the same.
- A refusal by another source is said in plain words.
- A pause of our music is answered as soon as the device took it. Before, the answer waited for the questions of a whole poll: on a pretend device that takes half a second
  for each answer, 3 seconds. The poll comes right after, and puts the state right when the device says otherwise.

What was seen is the error. That a real device disagrees with itself for a moment, and refuses for that, comes from reading the code and a pretend device.

## Changes
- `server/player.py`: `pause`, `_unless_so`, `TAKES_OVER`, `_file_loaded`. `server/streammagic.py`: the words. `server/otherserver.py`: `is_file`.

## Verification
- `tests/test_pause_play.py`: a pretend device that refuses what makes no sense, on both APIs. Eleven of its tests fail without the fix; the others hold what must stay, such as a pause
  that is needed because somebody pressed Play on the device.
- All the Python tests, ruff and bandit. Not tried on a real device.

## Files modified
- `server/player.py`, `server/streammagic.py`, `server/otherserver.py`
- `tests/test_pause_play.py` (new), `tests/test_player_logic.py`
