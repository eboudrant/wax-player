# The words of sets and of "one disc" are out of the code

## Intent
The owner wants Wax Player in French and Spanish. First the page's texts get out of the code, a part at a time, still in English: here the step that groups discs, "Make one disc", the suggestions on an album's page and in Settings > Tidy up, and the line for selected covers.

## Design
- The button that saves has a whole text for a wide screen and one for a phone, where it had one text with a piece that a phone hides. The space before "of 6 tracks" is a normal one now, one pixel narrower.
- index.html may also name a text for a title or a placeholder that differs from the spoken words: `data-say-title`, `data-say-placeholder`. The test compares them too.

## Verification
- The step, the suggestions and the selection drawn by the code before and after, in 23 steps with sample answers of the server, slow, refused and missing ones included: the same words and the same HTML, but for the button above.
- In the made-up language nothing but names and files is left in plain English, and nothing is wider than a phone.
- The page tests of this part in their container.

## Files modified
- `static/js/albumsets.js`, `static/js/onedisc.js`, `static/js/texts.js`, `static/texts/en.js`, `static/index.html`, `tests/texts.test.js`, the screenshots of that button, `CLAUDE.md`
