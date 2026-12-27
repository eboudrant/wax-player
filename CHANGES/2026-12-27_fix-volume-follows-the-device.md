# The volume slider follows the device after a click too

## Intent
**Prompts summary:** correct the small faults found by reading the page's code, the one with the volume first.

## Design
- **The volume.** After a click on the slider it kept the focus, and with the focus it never took the device's level again. When the volume was turned down elsewhere, the next step of the wheel counted from the old
  level: from 10 to 68 in the trial. Now only a finger or the main mouse button that is down holds the slider.
- **What a step counts from.** A notch of the wheel, the buttons, the arrow keys and a swipe counted from where the slider stood. Now from what this page asked for in the last two seconds, else from what the device said in
  the last six. When neither is there (the page was hidden, the server away), the level is asked for and nothing is sent: the next notch counts from the level of now. This also holds without a track, where the bar's
  slider was not kept up, and for another device chosen right after a change, here or in another tab: the level meant for the first does not reach the second.
- **A finger** that lies still in the middle of a swipe goes on from the level of now. A swipe before the level is known is no tap. Page Up and Page Down are ten steps from the level of now.
- **What is left:** what the device said may be some seconds old: up to four while nothing plays, about one while it plays. A knob turned in that moment is not seen yet. A step made by the server would close it.
- **The levels of a track** (the VU meters) are asked for again after a lost answer. Before, the needles stayed down for the whole track.
- **A track without a waveform** is asked about once. Before, once a second, and the server looked at the file each time.
- **A device test or a calibration that is closed while it starts** is stopped when the server's answer comes. Before, it went on without anybody to answer its questions, and the device took no command.

## Changes
- `static/js/player.js`: `_holdVolume`, `_levelNow`, `volumeStep`; `static/lab/volume.html`; `nowplaying.js`, `waveform.js`, `devicetest.js`, `calibrate.js`

## Verification
- Page tests: the slider after a click and while it is held, what a step counts from in seven cases, the levels, the waveform, the test closed early. The calibration by reading: it has the same three lines.

## Files modified
- `static/js/`: `player.js`, `nowplaying.js`, `waveform.js`, `devicetest.js`, `calibrate.js`; `static/lab/volume.html`; `tests/screenshots/views.spec.js`
