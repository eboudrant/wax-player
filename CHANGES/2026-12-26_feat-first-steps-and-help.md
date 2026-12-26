# No player found yet, and a way to ask for help

## Intent
Somebody new whose player is not found should not stop there, and should find where to ask.
**Prompts summary:** when the first-start wizard finds no player, say that one can listen in this browser meanwhile; one line for help in Settings.

## Design
- The wizard's second step says it under "No device found yet", once the search is over. A sentence, not a button: the step stays about network players, and "Skip for now" is there already.
- Help is one line under the list of Settings, not a page of its own: a link to the forms on GitHub, which says that it is public. It opens in a new tab, and GitHub is not told this server's address (`noreferrer`).
- It is there for everybody at home, also for who is no admin. "Find a setting" finds it by other words, such as "problem", and brings the list back.
- In the wizard, Back and then Next showed the folders again under the second step's buttons, when no player had come meanwhile. Corrected.

## Changes
- `static/js/setup.js`, `static/index.html`, `static/js/settings.js` (`INDEX`), `static/styles.css` (`.settings-help`).

## Verification
- A server with an empty music folder and no player: the wizard, in a browser. Settings on a desktop.
- Page tests for both, on a phone and a desktop.

## Files modified
The four above, `tests/screenshots/views.spec.js` and its pictures.
