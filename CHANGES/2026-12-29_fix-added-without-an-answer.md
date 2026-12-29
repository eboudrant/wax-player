# fix: a playlist that is open shows what was added, also when the answer is lost

## Intent
Prompts summary: look over the app for real faults and correct them.

## Design
Music added to the playlist that is open, or taken out again with Undo, was shown only when the server's answer arrived. When the connection broke off after the server had done it, the page went on showing the old list. Now the page reads the playlist again in this case too, as it does already after a removal. "Add" pressed again still counts once. A late answer no longer closes the window when it was opened again for other music.

## Changes
- `static/js/playlists.js`: `addTo`

## Verification
- `tests/screenshots/views.spec.js`: an answer lost while adding, pressed again, and lost at Undo

## Files modified
- the files above
