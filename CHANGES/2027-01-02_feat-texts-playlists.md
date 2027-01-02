# The words of playlists are out of the code

## Intent
The owner wants Wax Player in French and Spanish. First the page's texts get out of the code, a part at a time, still in English: here the Playlists tab, a playlist's page, "Add to a playlist", and the buttons that every list of tracks has.

## Design
- What is said after something was added or saved ("Added to Evening, without 2 tracks no longer in the library") is a whole sentence for each case.
- The words that are the same on each line of a list are made once for a language (`_words` in `playlists.js`), as a list may have thousands of lines.
- The design's page `static/lab/components.html` loads the texts too, as it loads this script.
- Lengths such as "1 h 7 min" belong to `helpers.js` and come with it.

## Verification
- Playlists drawn by the code before and after, in 24 steps with sample answers of the server, messages, questions and lines that cannot be played included: the same words and the same HTML.
- In the made-up language nothing but names and lengths of time is left in plain English, and nothing is wider than a phone.
- The page tests of this part in their container.

## Files modified
- `static/js/playlists.js`, `static/js/texts.js`, `static/texts/en.js`, `static/index.html`, `static/lab/components.html`, `CLAUDE.md`
