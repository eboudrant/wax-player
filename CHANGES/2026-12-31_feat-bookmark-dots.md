# Bookmarks as dots on the timeline, every track leads to its album, 10 seconds that add up

## Intent
The bookmarks of an episode are quieter to look at and easier to come back to. Prompts, in short: "bookmark need to be more subtle, like a small dot in
timeline", a drag snaps to it with what was saved in a small box, and two that are very close open a zoomed piece of the timeline.
 "every track in the UI should have a way to navigate to the album from existing overflow menu", "treat episode as track and podcast as album", "same for podcast name, album name, should be tappable". "+30 -30 should be animated and when tapped multiple time in a debounce period just accumulate time, btw let's do 10 instead of 30".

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

Every track leads to its album, every episode to its podcast:
- "Go to the album" / "Go to the podcast" in each menu a line has already, after what adds; not on that album's or podcast's own page. No new menu. The page
  opens with the track or the episode in sight.
- The name is a link where it stands by itself (Now Playing, the album's details, the Album tab, "Go on") and, with a mouse, in the lines of a list. A finger on
  such a line plays it; where the name led there by touch before (search, a podcast in a playlist), it still does. Plain text where there is no such page: another source or server, a file that is gone, a podcast not followed.
- The day of an episode in Now Playing still opens what its publisher says of it. The Album tab is in the drawer as before.

10 seconds back and forward:
- Each tap turns the arrow once and the number counts 10, 20, 30; the time and the waveform move at once. One jump of the sum is sent half a second after the
  last tap. The other button takes away; a sum of 0 is not sent. At the beginning and at the end it stops.
- Another track or a touch of the timeline drops what waits. With less movement nothing turns, the number still counts; a screen reader hears the sum once.
- A rule for every client: `shared/cases/jump-taps.json`.

## Changes
- `static/js/jumps.js` (new): the sum and the buttons. `static/js/browser-player.js`: the lock screen's 10 seconds.
- `static/js/links.js`: `albumLink`, and links that open a page with one line in sight. `static/js/album.js` `_trackInSight`, `static/js/podcasts.js` `_toAim`.
- `static/js/playlists.js`, `shortcuts.js`: the menus. `player.js`, `history.js`, `stats.js`, `browse.js`, `search.js`: the names in lines.
- `static/js/mark-dots.js` (new): the places, the snapping, the zoomed piece's places.
- `static/js/bookmarks.js`: the dots, `press` / `drag` / `lift` / `hover` / `next`, the box above.
- `static/js/nowplaying.js`: the seek bar asks them. `static/js/waveform.js`: `piece`, a part of the waveform larger.

## Verification
- `node --test tests/mark-dots.test.js tests/jumps.test.js` (the shared cases) and the page tests of bookmarks, of the added taps and of both ways to an album and a podcast, with new pictures.
- Dragged with real touch events in a phone's size, in four themes and without a waveform.

## Files modified
`static/js/mark-dots.js`, `static/js/bookmarks.js`, `static/js/nowplaying.js`, `static/js/waveform.js`, `static/index.html`, `static/styles.css`,
`static/js/{jumps,links,album,podcasts,playlists,shortcuts,player,history,stats,browse,search,browser-player}.js`, `static/lab/components.html`, `docs/using.md`,
`shared/cases/{bookmark-dots,jump-taps}.json`, `tests/{mark-dots,jumps,shared,player-bar}.test.js`, `tests/screenshots/views.spec.js` and pictures, `CLAUDE.md`
