# feat: a tap on the cover shows the album's details in its place, larger meters beside it

## Intent
Keep the right column of the Now Playing screen one size whatever plays, so the small meters can be larger: the album's
details move to the other side of the cover, a tap away.

Prompts summary:
- "let's add a tap, switch between cover and all the metadata, metadata size is variable so add sort of scrolling in
  the container if necessary. that way the part with the vu meter will be fixed size and we can make sure vu meter are
  full width", then "or not full width but larger"
- Beside the cover: the title, the artist and the album (owner's choice, from the plan)
- "how do you flip to details?": nothing on the screen said so on a tablet or a TV (no hover), so an info button in the
  top bar ("Yes, add it", "then merge it")

## Design
- One square, two sides: the cover (a button: "Show the album's details") and the details, a short crossfade between
  them (none with reduced motion). A tap on the details (not on a link, a button or a section's title, nor to select
  text) shows the cover again; so does Escape when the details have the focus (then Escape closes the screen as before).
  The side is remembered (`wp.npSide`). Nothing playing: the cover, nothing to turn over.
- The top bar's info button (beside Close) does the same and is lit while the details show; from the big meters it
  brings the cover's place back with the details. It sits on the left so that each side of the bar has two buttons:
  the bar is now a grid that keeps the device's name in the middle of the screen (it was 26 px left of it on a laptop,
  with one button on the left and two on the right).
- The details: the whole title, the artist, the album (to the Album tab), year, format, genre and the levelling, the
  track's place ("Track 2 of 6 · 3:41 · 3 plays", the disc on a set), and the album's story as in the Album tab
  (album.js `_albumInfoHtml`: sections, links, the Wikipedia credit). Another source on the device: what it reports.
  More than the square holds: it scrolls inside it, with a fade at the edge where it goes on; the mouse wheel scrolls it
  there (anywhere else on the screen the wheel is still the volume).
- Beside the cover: the title, the artist and the album, one line each (cut with "…", the whole title as a tooltip and
  on the details side). The facts line and the start of the story moved to the details. The right column's height no
  longer depends on what plays, and the small meters take the room: at 1280x800 they grow from about 146 px to 171 px high,
  close to the column's width; on a phone the cover grows a little.
- The big meters view has no cover to turn over: its title keeps two lines, as before.
- Found on the way: a layout pass could measure the play buttons while the last layout's narrow column still squeezed
  them (the round buttons shrank from 64 to 56 px when the Up next drawer opened at 1280x800), which left the volume row
  8 px below the waveform. The buttons no longer shrink, and the measures are taken free of the last layout's classes.

## Changes
- `static/index.html`: the info button `#npf-details-btn` beside Close; `#npf-art` holds `#npf-cover` and `#npf-details`; the facts line moved there, the story preview
  (`#npf-about`) is gone from the right column.
- `static/js/nowplaying.js`: `toggleDetails`, `showDetails` (the info button), `_showSide`, `_showTrackLine`, `_showMore` (the fades), `albumChanged`
  (after Refresh info), the click and Escape handling, the layout measured free of the last one.
- `static/js/album.js`: Refresh info updates the details side.
- `static/js/player.js`: `initVolumeWheel` leaves the wheel to a box with more to read (`data-wheel-scrolls`).
- `static/styles.css`: the top bar as a grid (the device in the middle), a disabled icon button, the two sides, the fades, the one-line title (two lines with the big meters), round buttons that
  never shrink; the blue look for the details.
- `static/js/np-layout.js`: comment.
- `tests/np-layout.test.js`: one line of text each gives larger meters, still level.
- `tests/screenshots/views.spec.js`: the details test (the same square, the right column unmoved, scrolling, the wheel,
  tap, Enter, Escape, remembered), the info button (also from the big meters), nothing playing (nothing to show), the
  device in the middle of the top bar at every size, a long title on one line beside the cover and on two with the big meters.
- Screenshots: `now-playing-details.png` (new) and the Now Playing ones.

## Verification
- `node --test tests/np-layout.test.js tests/demo.test.js`: pass.
- Screenshot tests (Docker): the Now Playing suite passes, with its layout rules at 10 sizes, cover and big meters,
  drawer open and closed, long titles; the same rules at 11 more sizes (360x780 to 3440x1440) pass too.
- Looked at: laptop cover and details, phone cover and details, a phone on its side, big meters, the Album drawer.

## Files modified
- `static/index.html`, `static/js/nowplaying.js`, `static/js/album.js`, `static/js/player.js`, `static/styles.css`,
  `static/js/np-layout.js`
- `tests/np-layout.test.js`, `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/*.png`
- `CLAUDE.md`, `CHANGES/2026-12-08_feat-np-details.md`
