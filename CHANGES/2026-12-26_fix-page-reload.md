# The open page no longer loads again under a finger after an update

## Intent
After the server was updated, a page left open on a phone went away at the first taps: the albums again, then the place one had asked for.
**Prompts summary:** the page on a phone loads itself again on a tap and the music is cut; find the cause and fix it.

## Design
A page takes the new version's files by loading again once the server says another version. It was meant to wait until nobody uses it, but it only looked at whether music plays in
this browser. The restart of the server has just ended that music, so nothing held it back, and a tap did not count.

Now it loads again when it is left (another tab or app, the phone locked), or when nobody touched it for ten minutes, as a tablet on a wall. As before not while music plays or is
paused in this browser, a dialog is open or something is typed. Until then the old page goes on with the new server.

The music of a browser still stops when the server restarts, as the page says before an update.

The page that is open during the next update is still the one from before: it loads again the old way once more.

## Changes
- `static/js/updates.js`: `_freshen`, asked at each status and as the page is left.
- `tests/rooms.test.js`: a time limit for a test that would have waited for ever instead of failing.

## Verification
- Safari in a phone simulator, with silent music and 1,200 pretend albums: 26.18.0 became 26.19.0 under a page that played, and it loaded again within a second of the server's
  answer. Without an update, nothing loaded it again in four rounds through all pages, and its memory did not grow.
- A page test on both screen sizes: taps after an update, 9 minutes, left, 10 minutes. It fails with the code of before.
- All the Python tests and the quick page tests.

## Files modified
- `static/js/updates.js`, `tests/rooms.test.js`, `tests/screenshots/views.spec.js`
