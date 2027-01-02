# The words of the device test are out of the code

## Intent
The owner wants Wax Player in French and Spanish. First the page's texts get out of the code, a part at a time, still in English: here the device test, its report, and the certified models.

## Design
- The lists of checks, questions and results hold keys of texts, which are said when they are shown, so a change of the language needs no new lists.
- The title "Device test" that a device shows on its own screen comes from the server and stays in English: the question about it quotes it as a value. The report that is sent stays in English too.
- "tested on 5 January: all good" is one text for each result, not a title in small letters.
- A note for translators: a button's longer spoken name has the word that is seen on it in it, in every language.

## Changes
- Stats makes the name of each bar once, for its bubble and for the table.

## Verification
- The device test drawn by the code before and after, in 32 states with sample answers of the server: the same words and the same HTML.
- In the made-up language nothing but names and formats is left in plain English, and nothing is wider than a phone.

## Files modified
- `static/js/devicetest.js`, `static/js/stats.js`, `static/js/texts.js`, `static/texts/en.js`, `CLAUDE.md`
