# feat: the artist's name in the player is a link

## Intent
The artist's name in the player bar and on the Now Playing screen leads to the artist page.

Prompts summary:
- "every title and artist name, every text that has a destination, should be clickable. ex artist name on player isn't a link"
- "why artist name in the player isn't clickable?? mini player and fullscreen player"

This is the first part: the two players. Titles, album names, lists and cards come later, on the same helper and style.

## Design
- **A real link** to `#library/artists/<artist>`: keyboard, middle click, long press and Back work as on any link. From Now
  Playing it closes the screen; Back returns to it, then to the page before it.
- **The rest of the bar still opens Now Playing**: the title, the album's name beside the artist, the cover.
- **An artist with no page stays plain text.** The artist page lists albums by album artist, so a guest ("A feat. B") or the
  artist of one track on a compilation has none. The artist of another source (a radio) is a link when the library has albums
  by that name.
- **Look**: at rest the text as before; the theme's primary colour and a thin line under the pointer, a ring with the keyboard.
- **A finger** gets a zone taller and wider than the letters (about 36 px high on the bar), the layout unchanged.
- **What would cover or narrow the artist page steps aside**: the drawer where it lies over the page (under 1024 px wide), an
  open dialog, and words left in the search box, which would hide some of the artist's albums.
- The two players draw at every poll: a link is replaced only when its text changes, so a click is never lost.

## Changes
- `static/js/links.js` (new): `artistLink(name)`, `hasArtistPage(name)`, `drawLinks(el, html)`, and one click listener for
  every `.wx-link`.
- `static/js/player.js`, `static/js/nowplaying.js` (beside the cover, and on the details side): use it.
- `static/styles.css`: `.wx-link`, `.wx-link-line`, from the design tokens.
- The component lab has a "Links on names" section.
- No change on the server: the page knows the album artists already.

## Verification
- Page tests on desktop and phone sizes: the bar and Now Playing (a click, a finger just beside the letters, Back), the details
  side, the keyboard, an artist with no page, a radio, the drawer, a dialog and the search box, the lab. All page tests: 231
  passed, no reference image changed (the blocks of both players measured the same as on `main`).
- Full Python suite: 386 OK. Node tests: 40 OK. ruff clean.
- Not tried with a real finger on a phone or a tablet, nor on the real library.

## Files modified
- `static/js/links.js`, `static/js/player.js`, `static/js/nowplaying.js`, `static/index.html`, `static/styles.css`
- `static/lab/components.html`, `tests/screenshots/views.spec.js`, `CLAUDE.md`
