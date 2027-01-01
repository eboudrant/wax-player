# The port for outside opens again when it stopped by itself

## Intent
Prompts summary: what happens to listening from outside when the thread that answers there ends for a reason of its own.

## Design
- "Open" is said only while that thread runs. When it ended by itself, the port and the invitations are closed at once, and it is opened anew as long as the switch is on and there is a PIN: after a pause, longer
  each time it does not hold, a minute at most. Before, outside stayed away until the next start of the server. The log says when it stops and when it is open again, not each try.
- The switch opens it at once, also while it waits. Off, a PIN that is gone and the end of the server end the waiting.
- When the system gives no thread for it, the port is not open, and closing it does not wait for ever. Also when it is the one that looks whether the PIN is still there.

## Verification
- `tests/test_outside_switch.py`: a port that stops by itself, once and each time; one that is taken for a while; the PIN, the switch and the end of the server while it waits; no thread to be had.

## Files modified
`server/door.py`, `tests/test_outside_switch.py`
