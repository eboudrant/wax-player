# A jam: the part of whoever is at home

**Date:** 2026-12-31
**Type:** feat

## Intent
Prompts summary: a jam, where friends add songs to what plays at home; an experimental feature, for home first.

The second of four parts, after the order of the songs: what a jam is, and starting, showing and ending one. **Nobody can turn it on yet and there is no way in for guests**: a constant in the code (`jam.BUILT`) keeps it shut until all four parts are there, whatever a setting or a request says. Nothing changes for anybody.

## Design
- One jam at a time, for the player that whoever starts it uses; not for the music in a browser, nor while a device is tested. It cannot start while private listening is on; what guests are shown when that is turned on later comes with their part.
- It needs Wax Everywhere (the way guests are to come in by) and an admin who turns on the experiment.
- In memory only. It ends when somebody at home ends it, after 6 hours, after 30 minutes without music, when its music goes to a browser, with either switch (also one that is back on a moment later), and with the server. Names, code and passes go with it; the songs that wait stay, as the house's.
- The code is 32 random bytes behind the "#" of an address, good for 15 minutes. Sending a guest away ends it too.
- A guest is a name of 1 to 20 letters and a number that is never given twice. No profile, no account. Nothing of it is logged or written down.
- The jam says who takes part, and the player follows. While the queue goes from one device to another nobody has it for a moment: whoever comes, goes or ends the jam just then is seen a few seconds later.
- Other music that comes to the jam's device joins the turns.
- The answers have the code in them, so they are for home only.
- No change of stored data, but for the switch in the settings.

## Changes
- `server/jam.py`, new. `GET /api/jam`, `POST /api/jam/start|name|code|close|away|skip|end`, `/api/settings/jam`; "jam" in `can` of `/api/hello` once it is on; `guest` in a queue's lines.

## Verification
- `tests/test_jam.py`: the constant, the code and its end, how many guests, sending one away, each way it ends, names (also with signs that turn the text around), the requests, and that none of it is there from outside. With two devices: the queue moves just as somebody starts, comes, goes or ends it, and all of that at once. Each rule was taken out once to see its test fail.
- Not here yet: the page, its demo, and the guests' own way in.

## Files modified
- `server/jam.py`, `server/handler.py`, `server/player.py`, `server/admins.py`, `server/hello.py`, `tests/test_jam.py`, `tests/test_admins.py`, `CLAUDE.md`
