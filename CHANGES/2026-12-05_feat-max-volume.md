# Maximum volume per device

## Intent
The owner asked: "I'd like to lock the volume to 50 (configurable per device)". Asked what "lock" means, they chose
a maximum (lower stays possible) that limits wax-player only: the device's knob, the StreamMagic app and the
WiimKnob can still go higher.

## Design
- Settings has a Devices section: one "Max volume" slider per device found (steps of 5, 100 = no limit). It is saved
  in `settings.json` (`max_volume`, keyed by device UDN), so it follows the device, not the browser.
- The server clamps every volume wax-player sets to the device's maximum, whatever the client sends.
- The player bar's slider ends at the maximum, the mouse wheel stops there, and the level shown in the middle of the
  screen says "max 50". A level set higher from elsewhere shows the slider pinned at its end.

## Changes
- `server/renderers.py`: `max_volume`, `set_max_volume`; each renderer in `/api/renderers` carries its maximum.
- `server/player.py`: `set_volume` clamps; the player state carries `max_volume`.
- `server/handler.py`: `POST /api/renderers/max_volume {"udn", "max_volume"}`.
- `static/js/player.js`, `static/index.html`: slider, wheel and overlay use the maximum.
- `static/js/settings.js`, `static/index.html`: the Devices section.

## Verification
- `tests/test_player_logic.py`: 80 is sent as 50 with a limit of 50, lower levels pass, other devices are not
  limited, 0 is refused, 100 removes the limit.
- Screenshot tests: the wheel stops at 50 and sends 50; the overlay shows "max 50"; Settings lists the devices with
  their limits (new `settings-devices.png`). Other desktop baselines changed because the fake device now has a
  limit of 50, so its slider at 32 is drawn further along.

## Files modified
- `server/renderers.py`, `server/player.py`, `server/handler.py`
- `static/js/player.js`, `static/js/settings.js`, `static/index.html`
- `tests/test_player_logic.py`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, PNG baselines
- `CHANGES/2026-12-05_feat-max-volume.md`
