# "Play on", lighter

## Intent
The owner found the list of devices too heavy. Prompts: "no need checkmark for selected state, we could set the device name in bold. Adding one more icon make the screen too heavy", "no need asleep text, the icon reflect the state already".

## Design
- The chosen device: its name in bold, the others in the regular weight, and its picture filled. Pixel's letters have one weight: there the others take the quieter text colour. No check mark, no ground behind the row.
- The second line says only what the device is: its model with the mark, or its rooms. No address, no "Asleep", nothing about where it plays: "Phone", "Tablet" or "Web browser" for another screen.
- The power button says whether a device is asleep: the text's colour while it is awake (it was green), about a third of it asleep.
- "Out of reach" stays in words: no picture says it.
- A screen reader still hears which one is chosen and which one is asleep.

## Changes
- `static/js/player.js`: one function draws every row of the list (there were two that did nearly the same).
- `static/styles.css`: the names' weight, the power button's two colours.
- `static/js/devicekinds.js`: another screen's device in a word.

## Verification
- Page tests: the chosen name, what a screen reader hears, the button's colours, a group of rooms without its address; the pictures of the list are made again.
- Looked at in the themes Wax (dark and light), Blue Glow, Silver Hi-Fi and Pixel.
- One page test about profiles waited for an answer from a page that loads itself anew, and failed half of the time on this computer, before this change too: it does not wait for it now.

## Files modified
- `static/js/player.js`, `static/js/devicekinds.js`, `static/styles.css`, `tests/screenshots/views.spec.js`, the pictures of the list
