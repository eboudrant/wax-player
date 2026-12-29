# feat: the discs of a set as one disc (the page's part)

## Intent

Songs that came one by one show as many albums. Grouped, they can now be one disc with tracks 1 to n instead of a disc each.

Prompts summary: "in the group disc could we have a way to flatten/merge the discs in 1 disc, maybe we'll need a way to set the track number too." The owner approved the
drawings: a choice of two without an outline, a number to type and a handle to drag. The server's part came in the change before this one.

## Design

- "Group discs" has a choice: "Each album is a disc" as before, or "All on one disc", which shows every track with its number.
- A number that is typed moves the track there, and the others make room. The handle works with the mouse, a finger and the arrow keys. A screen reader says the new place.
  A number still being typed counts, whatever is pressed next.
- "Order" offers what the files say: their names, the track numbers, as chosen. An order made by hand stays there to go back to.
- An album of several discs by itself has "Make one disc" above its tracks, and later "Back to 2 discs".
- A notice says what was made, with "Undo".
- An older server does not know it: the choice is not shown then.

## Changes

- `static/js/onedisc.js`: the orders, a typed number, a row. `static/js/albumsets.js`: the step. `static/js/album.js`: the way in from an album.
- `static/styles.css`: a choice of two, a small selector, a number in a row; all three on the components page.
- `demo/fake-api.js`: the demo can do it too.

## Verification

- `tests/screenshots/views.spec.js`: numbers typed, dragged and moved with the keys, other orders, made, undone; an album added and taken out; one album of two discs.
- `tests/shared.test.js` with `shared/cases/one-disc.json`, `tests/demo.test.js`.

## Files modified

- `static/js/onedisc.js`, `static/js/albumsets.js`, `static/js/album.js`, `static/styles.css`, `static/index.html`, `static/lab/components.html`
- `demo/fake-api.js`, `shared/examples/`, `CLAUDE.md`, and the tests above
