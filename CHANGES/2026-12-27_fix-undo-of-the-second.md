# Three small faults of the page

## Intent
**Prompts summary:** found by reading the page's code, each with a case that shows it.

## Design
- **The same message twice.** It is shown once, and its button was still about the first time: after two suggested sets refused in a row, Undo brought back the first one. Now
  it is about the last.
- **A cover on its way.** Chosen for one album, with the picker closed and opened for another before the answer came: that one closed. Now it stays.
- **The Discogs token.** While links are looked for, the page is drawn again every 5 seconds, and an empty field that somebody was about to paste into was lost. Now it waits, also when somebody
  begins while an answer is on its way. And one answer that did not come no longer ends the looking.

## Changes
- `static/js/toasts.js`, `static/js/covers.js`, `static/js/discogs.js`

## Verification
- `tests/screenshots/views.spec.js`: a test for each, they fail on the code before.

## Files modified
- `static/js/toasts.js`, `static/js/covers.js`, `static/js/discogs.js`, `tests/screenshots/views.spec.js`
