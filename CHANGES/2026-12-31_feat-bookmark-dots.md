# Bookmarks as dots on the timeline

## Intent
The bookmarks of an episode are quieter to look at and easier to come back to. Prompts, in short: "bookmark need to be more subtle, like a small dot in
timeline", a drag snaps to it with what was saved in a small box, and two that are very close open a zoomed piece of the timeline.

## Design
- A dot of 8 px on the waveform (or on the plain bar) in the bookmark's color, in place of the flag and its line. The 22 px above the waveform are free again.
- The timeline has the finger, not the dots: a press within 22 px of a dot (8 with a mouse) is for its bookmark, which opens; the music does not move. Beside
  it, a tap goes exactly there.
- A drag is caught within 8 px of a dot and held until 12 px; the dot grows and a box says time, color and text. Let go there, it plays from the bookmark, and
  the box stays 3 seconds: a tap on it opens the bookmark.
- Dots nearer than 16 px to the first of them are one place: the box shows that piece of the timeline larger, each at least 48 px from the next, and the music
  waits until one is chosen. Measured from the first, so that many in a row never hold the finger over a long way.
- A mouse over a dot is told the same. From the keyboard the arrows move as before; Page Up and Page Down on the timeline go to the next bookmark or the one
  before, and a screen reader hears it. The dots stay buttons with one stop.
- These sums are a rule for every client: `shared/cases/bookmark-dots.json`.

## Changes
- `static/js/mark-dots.js` (new): the places, the snapping, the zoomed piece's places.
- `static/js/bookmarks.js`: the dots, `press` / `drag` / `lift` / `hover` / `next`, the box above.
- `static/js/nowplaying.js`: the seek bar asks them. `static/js/waveform.js`: `piece`, a part of the waveform larger.

## Verification
- `node --test tests/mark-dots.test.js` (the shared cases) and the page tests of bookmarks, with new pictures.
- Dragged with real touch events in a phone's size, in four themes and without a waveform.

## Files modified
`static/js/mark-dots.js`, `static/js/bookmarks.js`, `static/js/nowplaying.js`, `static/js/waveform.js`, `static/index.html`, `static/styles.css`,
`shared/cases/bookmark-dots.json`, `tests/mark-dots.test.js`, `tests/screenshots/views.spec.js` and pictures, `CLAUDE.md`
