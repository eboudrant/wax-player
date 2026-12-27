# "Wax Everywhere": the page for listening away from home has a name

## Intent
What the settings called "Outside" is called "Wax Everywhere". **Prompts summary:** the name, with a few words that say what it does, chosen from two drawings.

## Design
- The list of settings: "Wax Everywhere", and under it "Listen away from home · open, 2 signed in". Beside a badge ("new device", "error") there is no room for both: it says how things are.
- Where a theme's font is wide or the letters are large, that line takes a second one, so that its end can be read. The other lines of the list stay as they are.
- The page's title, the messages and the guide use the name. Plain words stay plain: "Open to the outside", "Who may come in", "The address for outside".
- "Find a setting" finds the page by its name, by "outside" and by "away from home".
- Nothing else is renamed: `#settings/outside`, `/api/outside`, `OUTSIDE`, the guide's address and the files.
- The demo has no such page, so nothing changes there. Release notes that are out stay as they are.

## Changes
- `static/index.html`, `static/js/settings.js` (`PAGES`, `WORDS`), `static/js/outside.js` (`_summary`), two messages in `server/admins.py`, comments.
- `docs/listen-from-outside.md`, `README.md`. The guide says what the page was called before.

## Verification
- `tests/test_outside_switch.py` reads the message; page tests read the line in the list, with and without a badge, and search by all three. New pictures of the page.

## Files modified
- `static/index.html`, `static/styles.css`, `static/js/settings.js`, `static/js/outside.js`, `static/js/invite.js`, `server/admins.py`, `server/config.py`, `server/door.py`, `server/outsidecheck.py`,
  `docs/listen-from-outside.md`, `README.md`, `tests/test_outside_switch.py`, `tests/screenshots/views.spec.js`, pictures
