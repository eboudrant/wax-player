# A pause right after an album was started is not lost

## Intent
Seldom, a pause pressed just after an album had been started did nothing, and the music played.
**Prompts summary:** the rare pause at an album's start, left over from the work on pause and play.

## Design
A start is two requests to the device: the address of the track, then Play. A pause that comes between them must wait, else the Play undoes it. It did wait for music of our
own queue, but not when the device had been on a file that is no longer in the queue (the queue was cleared, or another server's music): that pause took another way.
Both go the same way now, and a pause that a later command has overtaken is not sent.

Still so: such a pause when the radio or another source was on before, and a pause while the device is being woken from standby.

## Changes
- `server/player.py`: `_file_teller`, used by `pause` and `_device_control`.

## Verification
- `tests/test_pause_play.py`: a pause between the two requests of a start, over a file that is not in the queue. Before, the pretend device played on.
- All the Python tests, ruff and bandit. Not tried on a real device.

## Files modified
- `server/player.py`, `tests/test_pause_play.py`
