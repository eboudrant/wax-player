# Pause and Play said twice, or a moment too early, are no error

## Intent
A client that paused and played was told "HTTP Error 400", more than once.
**Prompts summary:** find why play and pause give an error 400, and mend it: our music is driven by UPnP, a repeated command does nothing and gives no error, a pause that is
needed is never left out.

## Design
A streamer has two APIs: UPnP, which our music comes by, and its own, which the server uses for another source (radio, an input). Around a pause or a play the two can
disagree for a moment. The server then took its own paused track for another source that plays, showed it so, and sent the next command to the device's own API, which can refuse it.

Seen on a real device: for 0.4 to 1.2 seconds after a pause the state said "paused", and also "playing" and "another source". That the device refuses the next command for that,
with the 400, was only made to happen on a pretend one. The mended server was not tried on a real device.

- When the device's own API names our own track (its title and its artist), that is our music, whatever it says of its state, for 10 seconds after it paused: later it can be a
  stream that plays the same song. And for 3 seconds after our own pause, play or start of a track the
  disagreement is not taken for another source. At any other time another source counts at once, as before. An input switched on over our paused track in those 3 seconds shows
  that much later, and a pause of it does nothing until then.
- The file of a wax-player is paused and played by UPnP, also one that is no longer in the queue, or another server's that does not answer. Not once another source is on over
  it: then Play is for that source. Left as it was: such a file that was already paused when the server first saw it.
- Pause and Play are always sent, also when the server thinks it is so already: what it knows can be old, and what the device says can be late. When the device refuses, it is
  asked how it is, and there is no error when it is as wanted.
- Right after the opposite command the device may still be busy with that one: a command it refuses then is sent again every 0.3 seconds, for 3 seconds at most. A Play soon after a
  Pause starts the music.
- Commands are numbered as they come, and one at a time is sent and judged: when two cross each other, the last one wins, also while the first is being sent again. Sleep,
  another device and a picked track count as commands too. A pause that the device has not taken yet goes along to the other device. Not told apart: a pause while a play or an album is still waking the device from standby; the music then starts. On a
  device that needs seconds for each answer, the second command waits for the answer to the first.
- A device that is paused on an old track of its own queue is left paused, and Play goes on from there: before, the server started the next track by itself.
- When the device refuses a pause because it is between two tracks, the next one does not start. Play then starts the track that had ended.
  When the next one started just then, the pause is for that one.
- A refusal by another source is said in plain words.

## Changes
- `server/player.py`: `_poll`, `_device_control`, `_new_command`, `_command`, `_so_already`, `_names`, `SETTLES`, `_file_on`, `pause`, `resume`. `server/streammagic.py`: the words.
  `server/otherserver.py`: `is_file`. `server/upnp/device.py`: `UpnpError.status`, so that a refusal without a UPnP code can be told from no answer.

## Verification
- `tests/test_pause_play.py`: a pretend device that refuses what makes no sense, on both APIs, whose answers can be late, and which can still be busy. Among them what was seen
  on the real one, at 0, 0.4, 0.8 and 1.2 seconds after the pause; and a play 0.2 to 2.9 seconds after a pause. 39 deliberate mistakes in the new code are each noticed by a test.
- All the Python tests, ruff and bandit.

## Files modified
- `server/player.py`, `server/streammagic.py`, `server/otherserver.py`, `server/upnp/device.py`
- `tests/test_pause_play.py` (new)
