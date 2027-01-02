# The words of Updates and of the release notes' window are out of the code

## Intent
The owner wants Wax Player in French and Spanish. First the page's texts get out of the code, a part at a time, still in English: here the cards of a new version, Settings > Updates with the server's log, the questions before an update, and the window with the release notes.

## Design
- The release notes themselves, and what the server says about an update that failed, come in English and stay so for now.
- Versions, "Base", words in files and Docker's commands are the same in every language. Words of Synology's Container Manager have a note: as it shows them in that language.
- "Checked 5 minutes ago" and "Tomorrow after 04:00, when nothing plays." are whole sentences, one for each case.

## Changes
- Wax Everywhere: who is signed in is counted only where the text says it.

## Verification
- Updates drawn by the code before and after, in some 60 states made from the server's own example answers, cards, messages, questions and the log included: the same words and the same HTML.
- In the made-up language nothing but names, versions, commands and the release notes' text is left in plain English, and nothing is wider than a phone.
- The page tests of this part in their container.

## Files modified
- `static/js/updates.js`, `static/js/release-notes.js`, `static/js/outside.js`, `static/texts/en.js`, `static/index.html`, `CLAUDE.md`
