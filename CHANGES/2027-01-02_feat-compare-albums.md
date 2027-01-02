# Two albums compared, side by side

## Intent
Two copies or editions of an album: what is the difference? Asked for by the owner: "a way to compare 2 albums, only if you select 2", then "show all the details page side to side and maybe highlight what differ".

## Design
- In the library's selection "Compare" stands beside "Group" while exactly two albums are selected. The one selected first is on the left.
- Both album pages whole: cover, Play, heart, facts, folder, tracks, the story. What differs is bold, has a tint, a line and a word. One sentence at the top says it in short.
- Which track is which: by title first, wherever it stands, then by its place when the lengths are within 3 seconds. A track more at the beginning does not make all others "moved".
- Tracks without a number are paired by title only. Gone back to, both albums are asked again, and drawn anew only when something differs.
- Only looking: nothing is changed or removed. An address of its own: Back and a reload come here again, and closing gives the selection back as it was.

## Changes
- `static/js/compare.js`, a view of its own (`#compare/<left>,<right>`). Nothing new is asked of the server.

## Verification
- `tests/compare.test.js`: the pairs, the order, the lengths, the sentence, the facts.
- A page test on a phone's and a desktop's size: two and three selected, a server that does not answer, the page, an album opened and back, Esc, a reload.

## Files modified
- `static/`: `js/compare.js`, `js/albumsets.js`, `js/profiles.js`, `js/router.js`, `js/pagetitle.js`, `index.html`, `styles.css`, `texts/en.js`; tests
