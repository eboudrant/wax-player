# A control that is locked says why, and what to do

## Intent
The owner asked for "a tooltip explaining why a control is disabled": in Settings > Experimental podcasts and the jam were locked, and the reason was easy to miss.

## Design
- **A locked control looks locked, but the mouse, the keyboard and a finger reach it.** Then a small bubble has the reason and what to do, the one of the scan's words. Nothing
  else happens: the click, the Enter of its form and the space bar end there (`static/js/locked.js`).
- So it is not `disabled`, which nothing reaches. Its reason is in `data-why`: `Locked.html(why)` where it is drawn, `Locked.set(el, why)` later.
- `disabled` stays for what is over in a moment (something is being sent) or at an end (no next song), and for a field with its reason in words beside it.
- In Settings the sentence under the name stays, easier to read, and what it names leads there.
- The server's words say what to do as well, the same in both servers: "Turn on Wax Everywhere first.", "This server is set to stay offline. To use podcasts, set
  METADATA_ONLINE=1 in its project file." Without Docker: how to start it.

## Changes
Some 25 controls: switches, folders, backups, Discogs, updates, invitations, profiles, the trash, grouping albums, names and titles that are missing, a device out of reach,
shuffle and repeat in a jam.

## Verification
- A page test of the bubble: tap, its label, keyboard, mouse, Escape, and that nothing is sent.
- After every page test each control that is locked is looked at: one without a reason is a failure (`unexplained`, `tests/screenshots/page-style.js`).
- Tests of the server's sentences, in both servers.

## Files modified
- `static/js/locked.js` (new) and the scripts of those controls, `static/styles.css`, `static/index.html`
- `server/config.py`, `podcasts.py`, `jam.py`, `settingslist.py`, the same in `server-kotlin/`, and tests
