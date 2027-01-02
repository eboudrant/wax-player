# The words of Stats are out of the code

## Intent
The owner wants Wax Player in French and Spanish. First the page's texts get out of the code, a part at a time, still in English: here Stats, after the sleep timer.

## Design
- What index.html says itself keeps its English words and gets a key, `data-say`; a test compares the two.
- `sayHtml` puts an element round a value: the text and the values are made safe first, and a language's file never holds HTML.
- The server's names of groups ("Lossy", "1 to 4 years", "1990s") stay as they are in its answers; the page knows them and says them in its language.
- Numbers, shares and dates follow the language of the page. In a browser set to another language, the dates in Stats are therefore in English now, as the words around them.
- A translation may come from outside and its file runs in every browser, so a test lets it hold words and nothing else (asked for by the security review).

## Changes
- "1 album", no longer "1 albums"; "1,234 tracks" with its comma everywhere.
- The buttons for the period go on a second line when they have no room, as in a longer language on a phone.

## Verification
- The page of Stats drawn from the demo's data by the code before and after: the same, but for the two changes above.
- In the made-up language nothing but names is left in plain English, and nothing is wider than a phone.
- `tests/texts.test.js`, `tests/shared.test.js`.

## Files modified
- `static/js/stats.js`, `static/js/pagetitle.js` (the tab's title "Stats"), `static/js/texts.js`, `static/texts/en.js`, `static/index.html`
- `tests/texts.test.js`, `tests/shared.test.js`, `CLAUDE.md`
