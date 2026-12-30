# Two fingers on a cover: it grows, and goes back

## Intent
The owner asked to pinch the cover larger on an album's page and on Now Playing. Prompts: "Always spring back, pinch can translate", "like instragram".

## Design
- Two fingers that both begin on the cover lift it over the darkened page: apart it grows, together it moves along, and the point between them stays under them. It is never smaller than its place.
- It goes back as soon as one finger lifts. Nothing stays open, so there is no button and nothing to close. With less motion asked for, it is back at once.
- Everywhere else two fingers do what the browser does. When the page itself is enlarged that is so on the cover too, or it could not be made small again.
- A trackpad's pinch does the same. A mouse gets nothing new, and a wheel with the Ctrl key held stays the browser's.
- A pinch is no tap: it does not turn the cover to the album's details, and there is none on the details.
- The picture is the one that is shown, 800 pixels: nothing new is asked of the server.

## Changes
- `static/js/coverzoom.js`: `CoverZoom.on(box, shows)` for a box with a cover in it, `placed` for where it is drawn.
- `album.js` and `nowplaying.js` use it, `styles.css` draws it, the component lab shows it.

## Verification
- `tests/coverzoom.test.js`: the point under the fingers, the smallest and the largest.
- Page tests with the browser's own touches: grows, moves, goes back, begins anew; one finger beside the cover; a page that is enlarged; Now Playing with another track meanwhile, a tap and the details; a trackpad, Safari's events too (made by hand), with the cover drawn again or its page left meanwhile; less motion.
- Tried in Safari on a simulated iPhone, on both pages: the page keeps its size, and beside the cover the page's own zoom works as before.
- Not tried: a real phone, a trackpad in Safari.

## Files modified
- `static/js/coverzoom.js` (new), `static/js/album.js`, `static/js/nowplaying.js`, `static/styles.css`, `static/index.html`, `static/lab/components.html`
- `tests/coverzoom.test.js` (new), `tests/screenshots/views.spec.js`, `CLAUDE.md`
