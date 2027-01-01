# The order of the profiles

## Intent
Prompts summary: "a way to re-order profiles"; to the picture: "Yes, only on web".

## Design
- Settings > Profiles, for who may edit them, from two profiles on: six dots at the right end of each line. A line is dragged by them, or moved with the arrow
  keys while they have the focus. Saved when it is let go, without a word; not saved, it goes back and a short message says so.
- One order for everybody: in "Who is listening?", in the menu of the letter and in Settings. The answers of `/api/status` and `/api/profiles` say it as `place` (from 1; 0: none);
  their list stays as it was, `main` first, as a client may take the first one for it.
- Only the order on the screen. The first profile stays who a request without a profile is about, wherever it stands.
- `u.profiles.place`, 0 until somebody orders them. One without a place stands behind those that have one, so a new one comes last, also one made by a version
  that knows no order. That version reads and writes the table as ever.
- A profile without a colour of its own keeps the one it was shown in.

## Changes
- `POST /api/profiles/order` `{"ids": all of them}`, an admin's like the other changes of profiles; 409 when somebody came or went meanwhile.
- `static/js/linedrag.js`: dragging a line, taken out of the playlists as it was, now for lines of different heights too. Playlists use it as before.

## Verification
- `tests/test_profiles.py`: the order, `main` first in both answers whatever it is, a new one, one that goes, lists that do not fit, a table of before, a version that knows no order.
- Page tests: dragged, let go with Escape, quick keys with a slow first answer, the menu, an order that is not saved, also with the server away, news and a second move while a line is held or an answer is on its way; the playlists' own tests of dragging as they were.

## Files modified
`server/profiles.py`, `server/handler.py`, `static/js/linedrag.js`, `static/js/playlists.js`, `static/js/profiles.js`, `static/js/settings.js`, `static/styles.css`, `static/index.html`, `demo/fake-api.js`, `server/door.py`, `shared/`, `CLAUDE.md`,
`tests/test_profiles.py`, `tests/test_admins.py`, `tests/demo.test.js`, `tests/screenshots/`
