# The volume slider follows the device after a click too

## Intent
**Prompts summary:** correct the small faults found by reading the page's code, the one with the volume first.

## Design
- **The volume.** After a click on the slider it kept the focus, and with the focus it never took the device's level again. When the volume was turned down elsewhere, the next step of the wheel counted from the old
  level: from 10 to 68 in the trial. Now only a finger or a mouse button that is down holds the slider, and two seconds after it is let go the device's level counts, with the focus or without.
- **The levels of a track** (the VU meters) are asked for again after a lost answer. Before, the needles stayed down for the whole track.
- **A track without a waveform** is asked about once. Before, once a second, and the server looked at the file each time.
- **A device test or a calibration that is closed while it starts** is stopped when the server's answer comes. Before, it went on without anybody to answer its questions, and the device took no command.

## Changes
- `static/js/player.js`: `_holdVolume`; `nowplaying.js`, `waveform.js`, `devicetest.js`, `calibrate.js`

## Verification
- Page tests: the slider after a click and while it is held, the levels, the waveform, the test closed early. The calibration by reading: it has the same three lines.

## Files modified
- `static/js/`: `player.js`, `nowplaying.js`, `waveform.js`, `devicetest.js`, `calibrate.js`; `tests/screenshots/views.spec.js`
