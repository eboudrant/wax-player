# "Your bookmarks" in the Podcasts tab

## Intent
The owner's wish: all bookmarks of all episodes in one place, under the podcasts, and a button that leads there at once.

## Design
- **Under "Your podcasts"**: the last three bookmarks, and "Show all" when there are more. On a wide screen the three stand side by side.
- **The pill "Bookmarks"** beside "Liked", only when there is one: it shows all of them, the last made first. More are read while one scrolls.
- **A line**: the podcast's cover, the text as the title (without one the episode's name), the sign in its color, the place, and the episode. The button plays from there, a
  tap on the line opens the bookmark: text, color, remove.
- An episode that left its podcast: the line is gray and says "No longer available". It can still be opened and removed.
- **Only where the server can**: it needs one answer for all bookmarks, `bookmarks_all` in `/api/hello`, which only the Kotlin server has. With any other server nothing of
  it is shown or asked.

## Changes
- `static/js/yourbookmarks.js` (new), `static/js/hello.js` (new: what this server can, asked once).
- `static/js/bookmarks.js`: its dialog opens a bookmark of any episode. `static/js/podcasts.js`: the places in the tab.
- `demo/fake-api.js` has the answer for the tests, and does not say so in the demo.

## Verification
Page tests, phone and desktop: the three and all, playing, changing, removing and its way back, the search, more than one page with one that came meanwhile, an episode that is
gone, a text that looks like HTML, a server without the answer.
`tests/yourbookmarks.test.js`: how often the server is asked, with 500 bookmarks, slow answers, a search, one taken away elsewhere, and a server that is away.

## Files modified
- `static/js/`, `static/styles.css`, `static/index.html`, `demo/fake-api.js`, `tests/screenshots/`
