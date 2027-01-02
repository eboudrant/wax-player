# A record label can be hidden, in the web app

## Intent
A label that somebody does not want to see in the list of labels goes away with two taps, and comes back as easily. Only with the Kotlin server.

Prompts summary: hide a label from its menu, with Undo; bring it back in Settings; on an album its name stays and leads nowhere.

## Design
- "Hide this label" stands in the label's menu, in the list and on its page. A message says it, with Undo. The next label has the focus.
- Settings > Hidden labels is there only while some are hidden. "Show again" brings one back.
- It is an admin's, in the menu and on the server: a label is hidden for everybody, and Settings, where it comes back, are an admin's too.

## Changes
- `static/js/labels.js`, `browse.js`, `settings.js`; the words by key in `static/texts/en.js`.
- `GET /api/labels/hidden` says the albums of each too, or they would be among those whose label is not known. It can be read from outside as well, by who signed in.
- The demo hides labels as well.
- Lyrics: when a later scan finds some that the one before had not, a screen reader hears the new number.

## Verification
- `tests/demo.test.js`, `test_labels.kt`, `test_outside.kt`, and a page test on a phone and a desktop: hidden in the list, on the label's page and from a line, Undo, the name on an album, back in Settings with the keyboard.

## Files modified
- `static/`: `js/labels.js`, `js/browse.js`, `js/settings.js`, `index.html`, `styles.css`, `texts/en.js`; `demo/fake-api.js`; `tools/shared_files.js`
- `server-kotlin/`: `labels.kt`, `door.kt`, their tests, `shared/hidden_labels.md`
