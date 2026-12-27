# The invitation says where to scan it

## Intent
The window said "Scan it with the device", so one points the device's camera at the code, and nothing happens: it is no web address, on purpose.
**Prompts summary:** the sentence of the plan, above the code and large enough to be read first, with the place.

## Design
- "Scan it in wax-player on the device, not with its camera", and below it the way there. Both stand above the code and go when the code goes.

## Changes
- `static/js/invite.js`: `HOW`, in a place of its own above the picture.

## Verification
- The page's test: the sentence stands above the code, and is gone once a device is in. The pictures are new.

## Files modified
- `static/js/invite.js`, `tests/screenshots/views.spec.js` and the pictures `invite-code.png`
