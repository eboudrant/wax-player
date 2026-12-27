# Places where the page was cut, covered or in the browser's blue

## Intent
**Prompts summary:** correct what a look at all pictures of the page found broken; what would look different on purpose is not part of it.

## Design
- **Phone, text size "Large" or "Larger":** the player lay over the icons of the tabs. The tabs grow with the text; the player now stands above them by the same measure.
- **Up next:** the length of a track stood at the end of its artist and album, the first thing to be cut. It has its own place at the right, as in the other lists.
- **An artist, a genre, a tag on a phone:** the count goes under a long name in place of cutting the name.
- **Settings > Devices:** the arrow of "Sleep when idle" lay over "20 min".
- **Fields and ticks** in the theme's colours, not in the browser's blue; a tick in the theme's ink, as white on a light colour was hard to see.
- **Now Playing with the large meters:** shuffle and repeat stood outside their column at some widths. The room between the buttons is never more than the column has.

## Changes
- `static/styles.css`, `static/js/player.js`, `browse.js`, `settings.js`, `backup.js`

## Verification
- Five page tests; pictures before and after.

## Files modified
- the files above, `tests/screenshots/`
