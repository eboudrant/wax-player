# The record labels, a tab of the library

## Intent
The library by record label, as it is there by genre. Prompts summary: "integrate the notion of label to the filtering"; the owner saw a picture and said yes to it.

## Design
- A tab "Labels" after "Genres", made of the same pieces: cards with up to four covers, "Find a label...", most albums first or by name. No logos.
- Most labels of a library have a single album there. Those come after the cards as lines, always by name; a tap opens the album.
- "Label not known" with the number of albums is one line at the very end. An album without a label says nothing about it.
- On an album's page its labels stand after the genres, three at most, each leading to the label's albums.
- While the server looks for labels, one line above the cards says how far it is.

## Changes
- `static/js/labels.js`; `browse.js`, `album.js`, `library.js`, `init.js`, `index.html`, `styles.css`.
- The rules for every client: `shared/cases/labels.json`.
- The demo has some labels with a single album.

## Verification
- `tests/shared.test.js` reads the cases with the page's code.
- Page tests: the tab, its search, a label opened, its address, a name of any kind, the line while labels are looked for, a list that did not come.

## Files modified
- `static/js/labels.js`, `static/js/browse.js`, `static/js/album.js`, `static/js/library.js`, `static/js/init.js`, `static/index.html`, `static/styles.css`
- `demo/demo-data.js`, `shared/cases/labels.json`, `shared/README.md`, `CLAUDE.md`
- `tests/shared.test.js`, `tests/screenshots/`
