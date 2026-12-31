# A jam: the switch, the guide and the demo

**Date:** 2026-12-31
**Type:** feat

## Intent
Prompts summary: a jam, as an experiment: friends add songs to what plays at home, everybody in turn.

The last part. With it the switch **A jam with friends** is in Settings > Experimental, off at first.

## Design
- Off until an admin turns it on at home, and only while Wax Everywhere is open.
- While it is on, the page to sign in says the truth: "Only people on the list of this server get in, and guests of a jam while it runs."
- Guests find songs by searching only: the four songs by chance, shown before anything was typed, are gone, from the page and from the server.
- A guide of its own, `docs/jam.md`: how to start one, what guests can do and what they cannot, who can come in with a code, and how it ends.
- The demo has a jam too: two invented friends come in after some seconds and add songs in turn. The code there leads nowhere.
- The demo's queue follows the server's rules while a jam runs: turns after every change, repeat and shuffle rest, and what waits at the end is the house's.

## Changes
- `server/jam.py` `BUILT` is True.
- `/jam/some` is no address any more, and nothing in the server draws songs by chance.

## Verification
- `tests/test_jam.py` (off on a new server and on an updated one), `tests/test_backup.py` (and after a backup from before), `tests/test_jam_guests.py`, `tests/demo.test.js`.
- Tried in a whole with a pretend player that refuses the next song, answers late (2 and 14 seconds) or takes a change after the song has begun: the right order, Pause and Stop at home
  stay the last word, nothing hangs. The last kind plays about a second of the wrong song first. Not tried yet with a real player.

## Files modified
- `server/jam.py`, `server/door.py`, `server/guests.py`, `server/database.py`, `static/guest/page.js`, `tests/screenshots/guest.spec.js`, `demo/fake-api.js`, `shared/examples/`, `docs/jam.md`, `docs/listen-from-outside.md`, `docs/using.md`, `docs/queues.md`, `docs/README.md`, `tests/test_jam.py`, `tests/test_jam_guests.py`, `tests/test_backup.py`, `tests/demo.test.js`, `CLAUDE.md`
