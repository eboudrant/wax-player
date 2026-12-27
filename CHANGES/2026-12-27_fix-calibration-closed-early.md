# A calibration or a device test closed early stays closed

## Intent
**Prompts summary:** the last of the small faults found by reading the page's code: two windows of Settings > Devices that are closed and opened again for another device while an answer is still on its way.

## Design
- **Timing calibration closed while the clicks play**: a device may take seconds to stop. The answer came into the window whatever it showed by then: opened for another device, it showed the first one's result under the
  second one's name. Now an answer counts only for the window as it was when it was asked for.
- **Closed while it starts, and opened for another device**: the first device's clicks, or beeps, went on, as the page took them for the second one's. Now they are stopped, on the device where they began.
- Opened for another device at once, before the window had gone, nothing was stopped at all: now the run that is left stops then too.
- Stop or Save answered late do not close the window of another device, and the message names the right one.
- A double click on Start is one start.
- The same for a tap whose answer comes late, and for a start that is refused late.

## Changes
- `static/js/calibrate.js`, `static/js/devicetest.js`: `round`, counted at each opening, closing and start

## Verification
- `tests/screenshots/views.spec.js`: five tests; those about closing fail on the code before. Not tried on a real device.

## Files modified
- `static/js/calibrate.js`, `static/js/devicetest.js`, `tests/screenshots/views.spec.js`
