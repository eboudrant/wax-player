# The admin PIN in four boxes

## Intent
**Prompts summary:** a box for each of the 4 digits of the admin PIN, as in the picture the owner chose; the 4th digit sends it.

## Design
- **Four boxes** where the PIN is asked for. The digit just typed can be read for a second, then it is a dot. The last one is never shown. With the 4th the PIN goes, once: no button.
- **Wrong:** "This is not the PIN.", the boxes are red and empty, and the next digit goes in at once. Too many wrong ones: the time still to wait is counted down, then the boxes are ready. Nothing goes by itself.
  When the server is away, or something else is in the way, that is said without red boxes.
- **A new PIN** is typed in boxes, then once more. So a new one has 4 digits on the page. The server still takes 4 to 12.
- **A longer PIN** set before, or one the server does not know the length of (`four_digits`), keeps the field and the button.
- **Filled in at once** by a program: the boxes are full and an OK button comes. Nothing is pasted or dropped. Removing the PIN takes a button too.
- **One field lies over the boxes**, and holds only dots: no digit is in the page for a browser to keep. A screen reader hears one field, how many digits are typed, and before that the 4th one sends them.
- **A key held down** types one digit, or it would send one PIN after the other. **Closing the dialog** ends it at once: an answer that comes later opens nothing and draws nothing.
- 320 px wide with the largest text the boxes get narrower. With "reduce motion" the bar does not blink.

## Changes
- `static/js/numberboxes.js` (new), `static/js/admins.js`: the dialog; `static/styles.css`, `static/index.html`
- `static/js/modal.js`: `modal:hide`, told as a dialog closes
- `static/lab/components.html`: the boxes on their own

## Verification
- `tests/numberboxes.test.js`: what a change of the field means
- Page tests: sent once, wrong, a wait, filled at once, a longer PIN, removing it, a held key, Enter during a request, closing meanwhile, no digit left in the page,
  a keyboard that sends all it has written with each key, 320 px in each theme

## Files modified
- `static/js/numberboxes.js`, `static/js/admins.js`, `static/js/modal.js`, `static/index.html`, `static/styles.css`, `static/lab/components.html`, `tests/numberboxes.test.js`, `tests/screenshots/`, `CLAUDE.md`
