# The words of the first start are out of the code

## Intent
The owner wants Wax Player in French and Spanish. First the page's texts get out of the code, a part at a time, still in English: here the three steps of the first start (the music folder, the device, album info online or not).

## Design
- "Searching…" on the button and "Searching your network…" in the list are two texts: a translator may need another word for each.
- The example of a Docker mount is a value, not a part of the sentence: it is the same in every language.
- What the server itself says (why a folder cannot be added) stays as it comes.

## Verification
- The three steps drawn by the code before and after, with sample answers of the server, refused and missing ones included: the same words.
- In the made-up language (`?texts=long`) nothing but names and folders is left in plain English, and nothing is wider than a phone.
- GitHub's checks: the page tests, Python, JavaScript.

## Files modified
- `static/js/setup.js`, `static/texts/en.js`, `static/index.html`, `CLAUDE.md`
