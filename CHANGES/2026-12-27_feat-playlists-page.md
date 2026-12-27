# Playlists: on the page

## Intent
The server keeps playlists and plays them. Now they are on the page: a tab in the Library, a page for each, and "Add to a playlist" on every track and album.
**Prompts summary:** playlists on the web page as in the pictures the owner chose; a deleted one asks first and can be brought back for 30 days.

## Design
- **A tab beside Albums.** Cards with a cover made of the first four albums. Seven tabs are wider than a phone: the chosen one comes into view, and the names fade at an edge with more behind it.
- **A playlist's page is built like an album's.** A line is moved by its handle, with the mouse, a finger or the arrow keys. The cross removes it at once, with Undo.
- **A change is shown at once and says which line it is about.** When the server's answer is not the next version, somebody changed the playlist elsewhere: it is read again. Quick changes are sent one after
  another; one that fails goes back to how it was, and the page stays. When the page is
  closed or loaded again, what still waits is sent at once; of the moves of one line only the last.
- **A track whose file is gone stays, dimmed.** One line on top says that it is skipped, and can remove it.
- **"Add to a playlist"** is beside "Add to queue". On a phone and in the drawer the buttons of a track are one button now, with a menu of three: there was no room for one more. A tick shows a
  playlist that has the track already; it can be added again.
- **Up next has a menu** with "Save as a playlist" and "Clear what comes next", which was a button of its own.
- **Notes with Undo** are one at a time and stay for 8 seconds. A note shown while a window closed on a phone covered the player's buttons: it moves up now.
- **Outside** none of this shows: reading and changing playlists is not open there yet.

## Changes
- `static/js/playlists.js` (new): the tab, the page, the windows; `static/index.html`, `static/styles.css`.
- `static/js/browse.js`, `router.js`, `player.js`, `album.js`, `search.js`, `library.js`, `shortcuts.js`: the ways to it. `toasts.js`: a note with a button. `nowplaying.js`: Escape closes that screen only, not the page below it too. `profiles.js`: another person, their own playlists.
- `demo/demo-data.js`: playlists in the demo.

## Verification
- Page tests on a desktop and a phone: the order by mouse and keys, Undo, a name with HTML in it, a change made elsewhere, quick changes with a slow answer, a server that is away,
  another person. No test moves a line with a finger, or has more lines than are drawn at once.
- Looked at in a browser on invented data, at the width of a desktop and of a phone.
- A playlist of 5,000 lines on this machine: a line moved or removed is drawn in 27 to 90 ms.
- Not tried on a real phone.

## Files modified
- `static/index.html`, `static/styles.css`, `static/js/playlists.js` (new), `static/js/album.js`, `browse.js`, `keys.js`, `library.js`, `nowplaying.js`, `player.js`, `profiles.js`, `router.js`, `search.js`,
  `shortcuts.js`, `toasts.js`, `static/lab/components.html`
- `demo/demo-data.js`, `tests/demo.test.js`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js` and its pictures
- `README.md`, `CLAUDE.md`
