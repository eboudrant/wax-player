# The invitation says where to scan it

## Intent
A clearer text on where to scan the code of an invitation. **Prompts summary:** the sentence above the code, large enough to be read first, with the place.

## Design
- "Scan it in wax-player on the device, not with its camera", and below it the way there. Both stand above the code and go when the code goes.

## Changes
- `static/js/invite.js`: `HOW`, in a place of its own above the picture. `static/styles.css`: the space below the code.

## Verification
- The page's test: the sentence stands above the code, and is gone once a device is in. The pictures are new.

## Files modified
- `static/js/invite.js`, `static/styles.css`, `tests/screenshots/views.spec.js` and the pictures `invite-code.png`
