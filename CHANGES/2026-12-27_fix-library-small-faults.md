# The library's pages when answers come late, or not at all

## Intent
**Prompts summary:** correct the small faults found by reading the page's code: tags, hearts, Tracks, History, and dialogs that are closed while they save.

## Design
- **Tags**: one change after the other, each made to the tags that the one before left, so two in a row both stay. An answer that comes when another album is on the page changes only its own album.
  What is being typed stays.
- **The last album of a tag loses it** while the wall shows that tag: the wall is drawn whole again. A list of tags that did not come leaves the filter alone.
- **Hearts** are set in the lists that rows are drawn from too (Tracks, search, liked tracks): they no longer go empty at the next page or "Show all".
- **Tracks and History**: a page that did not come says so, with "Try again". Before, Tracks stood still or asked many times a second.
- **Tracks after a scan**: read anew, as many as there were, in place. The list stays until they are here.
- **Edit details, Edit set, Ungroup** closed while they save: the result is said, and nobody is taken to another page (but from the page of a set that is no more to its first album). `AppModal.close` waits for a dialog that is open, and not for one that is not.
- **History and Album in the drawer** end above the player bar, as Up next does: their last lines lay under it.
- Small ones: folders and "Add a disc" find names without their accents; the Liked chip shows its tracks on Albums only; tabs work in an empty library; Back before an album has come goes back once;
  Alt or Command with an arrow is the browser's, not the next album.

## Changes
- `album.js`, `browse.js`, `library.js`, `history.js`, `albumedit.js`, `albumsets.js`, `modal.js`, `api.js` in `static/js/`; `static/styles.css`

## Verification
- Page tests, "library: late answers and lost ones" (10).
- Not covered by a test: a set closed while it saves, the Liked chip on Genres, tabs in an empty library, the arrows.

## Files modified
- the files above, `tests/screenshots/views.spec.js`
