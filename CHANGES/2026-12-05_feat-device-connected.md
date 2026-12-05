# Connected device in green, no volume control without it

## Intent
The owner asked: "when the device is connected can it be shown in a green ?", then "if no device is connected I
expect no volume control".

## Design
- "Connected" means the last poll of the chosen device answered. The server keeps the flag (`Player.connected`):
  false until the first poll of a newly chosen device, false as soon as a poll finds the device unreachable, true
  again at the next answer. The player state carries it as `connected`.
- The header device button is green while connected, muted grey when the chosen device does not answer (its tooltip
  says so), and keeps its previous look when no device is chosen.
- `can_volume` is false while the device does not answer, so the slider, the mouse wheel and the volume overlay all
  go away with it.

## Changes
- `server/player.py`: `connected` flag, set by the new `poll_once()` (the poll loop body); `connected` in the state;
  `can_volume` needs it.
- `static/js/player.js`: the device button gets the `connected` or `offline` class and a matching tooltip.
- `static/styles.css`: green (`--green`) and muted colors for the button; hover still turns it to the accent color.

## Verification
- `tests/test_player_logic.py`: not connected before the first poll, connected after it, not connected (and no
  volume control) while the device raises, connected again when it answers.
- Screenshot tests: the button is green with a connected device; a device that does not answer is grey, says so in
  its tooltip and has no volume slider (new `header-device-offline.png`). Other baselines changed because the
  header's device name is now green.

## Files modified
- `server/player.py`, `static/js/player.js`, `static/styles.css`
- `tests/test_player_logic.py`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, screenshot baselines
