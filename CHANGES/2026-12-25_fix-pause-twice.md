# Pause and Play said twice, or a moment too early, are no error

## Intent
A client that paused and played was told "HTTP Error 400", more than once.
**Prompts summary:** find why play and pause give an error 400, and mend it: our music is driven by UPnP, a repeated command does nothing and gives no error, a pause that is
needed is never left out.

## Design
A streamer has two APIs: UPnP, which our music comes by, and its own, which the server uses for another source (radio, an input). Around a pause or a play the two can
disagree for a moment. The server then took its own paused track for another source, and the next command went to the device's own API, which can refuse it.
- For 3 seconds after our own pause, play or start of a track, that disagreement is not taken for another source. At any other time another source counts at once, as before. An
  input switched on in those 3 seconds shows that much later.
- The file of a wax-player is paused and played by UPnP, also one that is no longer in the queue, or another server's that does not answer. Not once another source is on over
  it: then Play is for that source.
- Pause and Play are always sent, also when the server thinks it is so already: what it knows can be old, and what the device says can be late. When the device refuses, it is
  asked how it is, and there is no error when it is as wanted. Right after the opposite command its word is not enough: then the refusal is said.
- Pause between two tracks: the next one does not start.
- A refusal by another source is said in plain words.

What was seen is the error. That a real device disagrees with itself for a moment, and refuses for that, comes from reading the code and a pretend device.

## Changes
- `server/player.py`: `_device_control`, `_so_already`, `SETTLES`, `_file_on`, `pause`, `resume`. `server/streammagic.py`: the words. `server/otherserver.py`: `is_file`.
- `server/upnp/device.py`: a refusal without a UPnP code has the HTTP status as its code, so that it can be told from no answer.

## Verification
- `tests/test_pause_play.py`: a pretend device that refuses what makes no sense, on both APIs, and one whose answers are late. Some of its tests fail without the fix; the others hold
  what must stay, such as a pause that is needed because somebody pressed Play on the device. 16 deliberate mistakes in the new code are each noticed by a test.
- All the Python tests, ruff and bandit. Not tried on a real device.

## Files modified
- `server/player.py`, `server/streammagic.py`, `server/otherserver.py`, `server/upnp/device.py`
- `tests/test_pause_play.py` (new), `tests/test_upnp.py`
