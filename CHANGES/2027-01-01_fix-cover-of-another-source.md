# The cover of another source

## Intent
Prompts summary: the cover of what a device plays from another source is fetched like all other pictures.

## Design
- A picture that lies on a device at home is asked there. One from the internet goes the way of the podcasts' pictures (`outward.COVER`), with less time, as a page waits for it.

## Verification
- `tests/test_device_art.py`, `tests/test_player_logic.py`.

## Files modified
`server/handler.py`, `server/outward.py`, `server/upnp/device.py`, `tests/`
