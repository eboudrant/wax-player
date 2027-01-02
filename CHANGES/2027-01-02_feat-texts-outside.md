# The words of Wax Everywhere and of invitations are out of the code

## Intent
The owner wants Wax Player in French and Spanish. First the page's texts get out of the code, a part at a time, still in English: here Settings > Wax Everywhere and the window that invites a device.

## Design
- These words say who gets in, so the English ones stay letter for letter. A note tells translators to say exactly the same, nothing softer.
- A port is a name, not a number: it goes into a text as it is, without a comma.
- Words of Google's own page ("Create client", "Authorized redirect URI") have a note: as Google writes them in that language.
- "A device" is the server's word for one that did not say its name; the page says it in its language.

## Changes
- The device test: a check that only a newer server knows is left out of a certificate, where it would have stopped the page of the devices (security's wish). "The round arrow does one check again, on its own." is a whole sentence now, also for a screen reader, and the title shown as on the device's screen is marked as English (accessibility's wishes).

## Verification
- Wax Everywhere and the invitation drawn by the code before and after, in 37 states with sample answers of the server, questions and messages included: the same words and the same HTML.
- The page tests of this part in their container, 72 of them. They had found what the comparison missed: without an admin PIN the server does not say who is in, and the page counted them.
- In the made-up language nothing but names and addresses is left in plain English, and nothing is wider than a phone.

## Files modified
- `static/js/outside.js`, `static/js/invite.js`, `static/js/devicetest.js`, `static/js/texts.js`, `static/texts/en.js`, `static/index.html`
- `tests/screenshots/*/devicetest-result.png` (the sentence above), `tests/texts.test.js`, `tests/test_outside_guide.py` and its twin `test_outside_guide.kt` (the guide's words are compared with the texts), `CLAUDE.md`
