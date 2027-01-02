# The words of correcting an album are out of the code

## Intent
The owner wants Wax Player in French and Spanish. First the page's texts get out of the code, a part at a time, still in English: here the form "Edit album" and the window that finds the titles of its tracks online.

## Design
- A label in a sentence ("Title is edited. Undo") is a value: a note asks the translator for a form that fits all four.
- The names of the editions' countries, and the reasons that the server gives, stay as they come.

## Verification
- GitHub's checks: the page tests, Python, JavaScript.
- The form and the window drawn by the code before and after, and their width on a phone in the made-up language (`?texts=long`): to do before the merge.

## Files modified
- `static/js/albumedit.js`, `static/js/albumtitles.js`, `static/texts/en.js`, `static/index.html`, `CLAUDE.md`
