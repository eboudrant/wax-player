# Volume set from wax-player lands at half the level on the Evo

## Intent
The owner noticed: "the volume control show N on the web ui but N / 2 on the cambridge ... bug ?"

## Design
- Measured on the Evo 150 SE: UPnP `SetVolume 8` gives volume step 4 (StreamMagic `zone/state`), and `GetVolume`
  then reports 4. Reading is right; setting is halved by the device. So the slider jumped back to half of what was
  dragged, and the Evo showed half.
- StreamMagic's own `zone/state?volume_percent=N` sets exactly N (checked: 8 gives step 8, percent 8). On devices that
  answer StreamMagic, wax-player now sets the volume there. Other renderers keep UPnP RenderingControl. Reading still
  uses UPnP `GetVolume`, which matches the device.
- The WiimKnob uses the same StreamMagic API for volume, so both now agree on the scale.

## Changes
- `server/streammagic.py`: `set_volume`.
- `server/player.py`: `set_volume` uses StreamMagic when the device supports it.

## Verification
- `tests/test_player_logic.py`: volume goes to StreamMagic (clamped to 100) and not to UPnP on a StreamMagic device;
  other renderers still get UPnP `SetVolume`. All Python tests pass.
- On the Evo: UPnP 8 gave step 4; StreamMagic 8 gave step 8; volume put back to 7 after each check.

## Files modified
- `server/streammagic.py`, `server/player.py`, `tests/test_player_logic.py`, `CHANGES/2026-12-05_fix-evo-volume-scale.md`
