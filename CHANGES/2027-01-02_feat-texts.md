# What the page says can be said in another language: the way, and the sleep timer as the first part

## Intent
The owner wants Wax Player in French and Spanish, the web app first: first its texts out of the code, still in English, then the translations.

## Design
- `say(key, values)` gives a text. The browser's own `Intl` knows each language's plurals and numbers, so there is no new dependency and no build step.
- A file per language in `static/texts/`, with notes for who translates. What a language does not have yet is said in English.
- A whole sentence is one text, as another language has another order.
- `<html lang>` follows the language: a screen reader takes its voice from it.
- `?texts=long` shows a made-up language, longer and with accents: what stays plain English is still in the code, what is cut off has too little room.
- What the server says stays in English for now: its errors and the list of settings.
- No setting and no choice yet: the page is in English, word for word as before. No server file is changed.

## Changes
- The sleep timer: its line in the device picker, its menu, the moon and the power button.

## Verification
- `tests/texts.test.js`: every language has every text, the same values and all forms of its plurals; each key that is said is there, and no text is left over;
  the sleep timer says the same words as before, and none of it is plain English in the made-up language.
- Looked at in the demo, in English and in the made-up language.

## Files modified
- `static/js/texts.js`, `static/texts/en.js` (new), `static/js/sleep.js`, `static/js/shortcuts.js`, `static/index.html`
- `tests/texts.test.js` (new), `CLAUDE.md`
