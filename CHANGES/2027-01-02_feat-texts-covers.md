# The words of choosing a cover and of Discogs are out of the code

## Intent
The owner wants Wax Player in French and Spanish. First the page's texts get out of the code, a part at a time, still in English: here the window that finds a cover, and Discogs in Settings > Services.

## Design
- The two sentences that Discogs asks for ("Data provided by Discogs.", and the one about its API and its trademark) stay in the code, in their own words: not to be translated.
- The names of the sources, and what the server says of a cover or of a token, stay as they come.

## Verification
- GitHub's checks: the page tests, Python, JavaScript.
- Both drawn by the code before and after, and their width on a phone in the made-up language (`?texts=long`): to do before the merge.

## Files modified
- `static/js/covers.js`, `static/js/discogs.js`, `static/texts/en.js`, `static/index.html`, `CLAUDE.md`
