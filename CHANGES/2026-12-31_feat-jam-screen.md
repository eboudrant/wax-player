# A jam: the screen of whoever is at home

**Date:** 2026-12-31
**Type:** feat

## Intent
Prompts summary: a jam, where friends add songs to what plays at home; to start one is a small icon in Up next, not a large button.

The page's part for the host. **Nobody sees any of it yet**: the constant `jam.BUILT` still keeps the jam shut, and with it the switch in Settings is not even named. There is still no way in for guests, and nothing at the entrance for outside changes.

## Design
- Up next: a small icon, two friends and a plus, starts a jam at once and shows its code. It is there only when the experiment is on and a device at home is chosen.
- While a jam runs, a line under the head has everybody's letter, how many they are and "Show code". On another device it says which one.
- The button of Up next has a small badge with how many take part, on every page. Shuffle and repeat are faint and take no tap meanwhile: the turns decide.
- Each song shows the letter of who added it, in their own colour; a screen reader says the name. The host's songs move among each other; a guest's have no arrows. Every song can be taken out.
- For the turns everybody at home is one, but a song that somebody else at home added shows their letter, not the host's.
- In the last 20 seconds of a song the next one stays, also when an arrow is pressed: the device has it already.
- The window "Your jam": the name that friends see and its pencil, the code and how long it lets somebody in, a new code, who is there and how many songs each added, removing somebody, whether guests may skip, and the end.
- A name that a guest typed is text only: it stands in an element of its own that turns nothing around it, and is cut by its width.
- The page asks about the jam every 3 seconds while Up next or the window is open, otherwise only while one runs and as often as it asks how the server is. At home only.

## Changes
- `static/js/jam.js`, new. `/api/status` has `jam` at home ("", "can", "runs"), a guest has a `color`, `/api/settings/jam` has `built`.

## Verification
- `tests/test_jam.py`: the colours, what the page is told at home, and that outside it is told nothing.
- Page tests, on a phone and a desktop: start, the line, whose song is whose, which songs move, a new name, removing somebody, the end, odd names, a jam on another device, every theme on a small phone, and that without the switch nothing of it is there or asked for.
- Not here yet: the guests' way in, the sentence on the sign-in page, the guide and the demo. They come with the part that opens it.

## Files modified
- `static/js/jam.js`, `static/js/player.js`, `static/js/settings.js`, `static/js/init.js`, `static/index.html`, `static/styles.css`, `server/jam.py`, `server/handler.py`, `demo/fake-api.js`, `shared/api.json`, `tests/test_jam.py`, `tests/screenshots/`, `CLAUDE.md`
