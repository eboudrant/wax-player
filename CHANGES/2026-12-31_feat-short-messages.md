# Short messages in a new shape

**Date:** 2026-12-31
**Type:** feat

## Intent
**Prompts summary:** the messages that say what was done or what went wrong look old. Give them a new look.

## Design
- As wide as its words, over the player bar, at least 48 high. A sign says what kind it is: a tick, "!", "i", or the cover of the album it is about. One button at most.
- It rises as a round with its sign and opens to its width. The next one takes its place. Where less movement is asked for, it only fades.
- One at a time: no stack, no "+N more", no "Clear all", no x, no line that runs out. A swipe down or sideways and Esc close it.
- An error stays 4 seconds before anything but another error takes its place. A notice (a new album, a new version) comes back once, for the rest of its 30 seconds and 4 at least, when something else was said meanwhile.
- A new album has "Show" only. Several at once are one message. A new version has "What's new", whose window has the button to update.
- A text longer than two lines is cut; a tap shows all of it.

## Changes
- `toasts.js` is written anew; `toast` and `actionToast` stay the way to it, a button is now `action: [name, what it does]`.
- The window of the release notes: its buttons are no longer under the player bar on a phone, and it leads to "How to update" where the server cannot do it itself.
- The page of a jam's guests has the same shape.

## Verification
- `tests/screenshots/views.spec.js`: one at a time and the signs, errors, swipes and Esc, notices, the look, a long text, new albums, new versions. `tests/shared.test.js`.
- Looked at in all six themes, on a phone and a computer.

## Files modified
- `static/js/toasts.js`, `helpers.js`, `library.js`, `updates.js`, `albumsets.js`, `playlists.js`, `podcasts.js`, `bookmarks.js`, `static/styles.css`, `static/guest/page.css`, `server/door.py`, `static/lab/`, `docs/design-system.md`, `tests/`
