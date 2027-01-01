# Players that announce themselves

## Intent
Prompts summary: a closer look at what a player says of itself on the home network before the server goes by it.

## Design
- An address that came by an announcement or a search is asked only when it is that of a device in a home network, in numbers, and not loopback. So are the other rooms that a speaker names. The ones that
  the owner gives, and the saved one, stay as they are.
- A player's commands go to its own address. One whose description names another is not taken, and the log says why, once. A service that is not needed is left out.
- No redirect is followed there, an answer has 1 MB at most, and no proxy of the system is asked for a device at home.
- What was refused is remembered for 500 addresses at most.

## Verification
- `tests/test_renderer_retry.py`, `tests/test_upnp.py`.
- Three real players of two makers were looked at: each names its own address only.

## Files modified
`server/upnp/device.py`, `server/upnp/ssdp.py`, `server/renderers.py`, `tests/`
