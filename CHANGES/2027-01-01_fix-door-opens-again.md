# The port for outside opens again when it stopped by itself

## Intent
Prompts summary: what happens to listening from outside when the thread that answers there ends for a reason of its own.

## Design
- "Open" is said only while that thread runs. When it ended by itself, the port is closed properly and opened anew within some seconds, as long as the switch is on and there is a PIN. Before, outside
  stayed away until the next start of the server.
- When the system gives no thread for it, the port is not open, and closing it does not wait for ever. Also when it is the one that looks whether the PIN is still there.

## Verification
- `tests/test_outside_switch.py`: a port that stops by itself, one that is closed in that moment, no thread to be had.

## Files modified
`server/door.py`, `tests/test_outside_switch.py`
