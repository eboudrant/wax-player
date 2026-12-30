# fix: what the page says and does without an answer

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: look through the web page for faults that a person can meet, on a phone first; each shown by a test that fails before.

## Design
- Liked, without an answer: "No liked track yet". Now: "The liked tracks did not load. Try again".
- A search without an answer showed the tracks of the search before it under the new words. Now it says so.
- The drawer's album and history stayed at "Could not load" until they were closed and opened. They have "Try again" too, and a history that is there
  stays.
- The status of the library was asked for without an end to the waiting: a line that went away unseen (another Wi-Fi) ended the asking for good.
- Two quick taps on a heart both said "like", as the heart changed only with the answer. It shows the tap at once; a second one takes the first
  back and is sent after it; a like that could not be saved goes back to what it was, and it stays with the person who tapped.

## Changes
- `static/js/api.js`, `library.js`, `search.js`, `album.js`, `history.js`, `init.js`

## Verification
- Page tests for each, which fail on the code before

## Files modified
- `static/js/`, `tests/screenshots/views.spec.js`
