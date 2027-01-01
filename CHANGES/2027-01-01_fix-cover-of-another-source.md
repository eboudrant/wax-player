# The cover of another source

## Intent
Prompts summary: the cover of what a device plays from another source is fetched like all other pictures.

## Design
- A picture that lies on a device at home is asked there. One from the internet goes the way of the podcasts' pictures (`outward.COVER`), with less time, as a page waits for it. So it is asked by https at
  the usual port: one that is only found otherwise is not shown.
- With `METADATA_ONLINE=0` none comes from the internet.
- A cover that does not come leaves the empty one, in the bar and in Now Playing.

## Verification
- `tests/test_device_art.py`, `tests/test_player_logic.py`, `tests/screenshots/views.spec.js`.

## Files modified
`server/handler.py`, `server/outward.py`, `server/upnp/device.py`, `static/js/`, `docs/configuration.md`, `tests/`
