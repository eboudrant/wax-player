# An episode's line has its length and a heart, and the newest podcast comes first

## Intent
The owner's wishes: like an episode where it stands in its list, see its length as on a track, and have the podcasts "ordered by last updated".

## Design
- **The line of an episode** in its podcast's list: the length on the right, before a heart that is always there. The second line keeps the date, and what is left of
  one that was begun. "Like" leaves the line's menu, as the heart does it.
- **Among the liked episodes**, with the cover in front, the length stays in the second line: there is less room.
- **Your podcasts**: the one with the newest episode first. By name where two are the same or have none.

## Changes
Only the web app. The order is a rule of every client, so its cases are in `shared/cases/podcasts.json` (`order`).

## Verification
- `tests/shared.test.js` runs the cases on the page's own code.
- Page tests: the tab, a podcast's page, liking on the line.

## Files modified
- `static/js/podcasts.js`, `static/styles.css`, `shared/cases/podcasts.json`, `tests/shared.test.js`, `tests/screenshots/`
