# The first opening waits for an answer

## Intent
A browser that is opened for the first time begins with itself. When the server needs more than a second to say how its queues are set, it decided all the same, and in a house with one queue for everyone it stayed apart.

Prompts summary: a wrong case found while the first opening was read for speed.

## Changes
- `static/js/rooms.js`, `static/js/api.js`: without an answer the browser shows the common device, and the next opening decides, unless a device was chosen or something was pressed before.

## Verification
- `tests/rooms.test.js`: no answer twice, then one; something pressed or chosen meanwhile.
