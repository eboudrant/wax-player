# feat: one disc at a time on the page of an album with many discs

## Intent

An album of many discs was one long list. The page had a row of number buttons to jump to a disc: they said no names and were gone once one
scrolled. On a phone a late disc was some ten screens down.

Prompts summary: a better way to move between the discs. On a first drawing: "can we have a disc selector at the top and a way
to show them all on a flatten way, default is filtered with a selector", then "make the selector without the outline". The owner approved the drawing.

## Design

- From 4 discs on, a bar above the tracks says the disc shown and opens the list of all, with name and count of tracks. It stays at the top
  while the tracks pass. Two or three discs are one list, as before.
- The page opens with one disc: of the track it was opened for (from a search), else the one that plays, else the one chosen last on this
  device, else the first. This rule is for every client, so its cases are in `shared/cases/album.json` (`first`).
- "All" shows every track in one list. The bar then says the disc one is in, and a choice goes there. Switching either way, the disc in the
  bar stays in view.
- A tap on a track plays the album from there and goes on into the next disc, whatever is shown. The buttons above the tracks are for the one disc.
- The list is the app's own popup menu, which learned three things: a long list under its button, a choice that closes it, and typed numbers.
- On a phone these albums have a small cover beside the title and their chips in one row that slides, so that the discs and the first tracks show at once.

## Changes

- `static/js/discs.js` (new): the bar, the choice, "All". `album.js`: the number buttons are gone, an album can be opened for one of its tracks.
- `popmenu.js`: `last`, `number`, `{ list: true }`.
- An album's name beside a track, in a search and in the track list, opens the album at that track's disc.
- Grouping discs that takes longer than 5 seconds says so, and that the step can be closed meanwhile (`albumsets.js`): its button says "Close" then, no longer "Cancel". The button keeps its width while it works.
- The component lab shows the bar, "All" off and on, a button at work and the line of news.

## Verification

- `node --test tests/shared.test.js`: which disc is shown first, on the page's own code.
- Page tests on a phone and a desktop: the keyboard, typed numbers, focus, what is played and queued, a disc without a name, music going on to the
  next disc, "All" with a last disc too short to come up to the bar, a track from a search, large text.
- `tests/test_backup.py`: a test made its version numbers from the clock and failed about one time in a hundred, when two were the same.

## Files modified

- `static/js/discs.js`, `static/js/album.js`, `static/js/popmenu.js`, `static/js/search.js`, `static/js/browse.js`, `static/js/albumsets.js`, `static/styles.css`, `static/index.html`
- `static/lab/components.html`, `static/lab/themes.html`
- `shared/cases/album.json`, `tests/shared.test.js`, `tests/test_backup.py`, `tests/screenshots/views.spec.js` and its pictures
- `CLAUDE.md`
