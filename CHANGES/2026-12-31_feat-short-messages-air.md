# Short messages have more room

## Intent
Prompts summary: a picture with today's message and one with more space around the cover and the words was shown; "Yes, more air".

## Design
- At least 60 high (48 before), 20 before the sign, 16 after it, 28 before the button's word, 24 at the end. A cover is 32.
- The button is a plain word in the theme's accent color, without a ground of its own. It can be pressed over the whole height, as far as the edge.
- The place, the movement, the times and the words stay. The jam guests' page gets the same sizes.

## Changes
- `static/styles.css` (`--wx-toast-action`), `static/js/toasts.js`, `static/guest/page.css`.

## Verification
- A page test for its height and for where the button reaches, with pictures: without a button, with one, too long for a line.

## Files modified
- `static/styles.css`, `static/js/toasts.js`, `static/guest/page.css`, `tests/screenshots/`
