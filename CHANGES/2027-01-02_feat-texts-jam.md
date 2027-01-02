# The words of the jam and of the meters' timing are out of the code

## Intent
The owner wants Wax Player in French and Spanish. First the page's texts get out of the code, a part at a time, still in English: here the jam (what people at home see) and the calibration of the meters.

## Design
- A name inside a sentence stays a value of a whole sentence, with our own element round it (`sayHtml`).
- `Texts.date(d, kind)`: each way to write a date is made once for each language, as the numbers are (asked for by the performance review). Stats uses it, and makes only the date that it shows.
- `data-say-label` in index.html also gives its words to the element's title.
- The guests' page (`static/guest/`) loads nothing of the page and comes later.

## Verification
- The jam and the calibration drawn by the code before and after, in 17 steps with sample answers of the server: the same words and the same HTML. Stats too.
- In the made-up language nothing but names is left in plain English, and nothing is wider than a phone.

## Files modified
- `static/js/jam.js`, `static/js/calibrate.js`, `static/js/stats.js`, `static/js/texts.js`, `static/texts/en.js`, `static/index.html`
- `tests/texts.test.js`, `CLAUDE.md`
