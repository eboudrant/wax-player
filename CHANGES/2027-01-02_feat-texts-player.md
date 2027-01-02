# The words of the Now Playing screen are out of the code

## Intent
The owner wants Wax Player in French and Spanish. First the page's texts get out of the code, a part at a time, still in English: here the Now Playing screen with the lyrics, the labels of the bar at the foot, and what the library says while it loads.

## Design
- Left for the part of `static/js/player.js`, `jumps.js` and `bookmarks.js`, which write them too: Play, Shuffle, Repeat, 10 seconds back and forward, the bookmarks.
- "1 track queued", no longer "1 tracks queued". The number of albums in the top bar has its thousands apart, as in the line under it and as the queue now: "1,234 albums".

## Verification
- The bar and the screen drawn by the code before and after, for a track, an episode, another source, a queue that waits, nothing, with lyrics and when they fail, and the library's messages: the same words but for the two above.
- In the made-up language (`?texts=long`) nothing is wider than a phone.
- GitHub's checks: the page tests, Python, JavaScript.

## Files modified
- `static/js/nowplaying.js`, `static/js/lyrics.js`, `static/js/init.js`, `static/texts/en.js`, `static/index.html`, `tests/screenshots/views.spec.js` (the number in the top bar), `CLAUDE.md`
