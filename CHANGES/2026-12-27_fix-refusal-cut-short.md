# A device's refusal that breaks off

## Intent
**Prompts summary:** read the server's code for faults, each with a test, and correct the small ones. This one is from the calls to a device.

## Design
- A device that refuses a command answers with an error and its reason. When the connection ended in the middle of that reason, the error was of another kind than the one the player expects from a device: the press of a
  button ended with a general server error, and what the player does after a refusal was not done.
- It now counts as a refusal without a reason. The same for an answer that takes too long.

## Changes
- `server/upnp/device.py`: `Device.call`

## Verification
- `tests/test_upnp.py`: three ways of breaking off; each fails on the code before.

## Files modified
- `server/upnp/device.py`, `tests/test_upnp.py`
