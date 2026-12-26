# The switch in Settings opens the port for outside

## Intent
Until now the port for outside needed a line in the project's file, `OUTSIDE=1`, before Settings > Outside was even there. Now the switch on that page is enough.
**Prompts summary:** no line in a file for this; a switch in Settings, off at first, that an admin with a PIN turns on; design first, then the security view, then the code.

## Design
- **No PIN, no door.** The port is open only while the switch is on and there is an admin PIN. Without one the page asks for a PIN first and shows nothing else, on the server too: no
  address, nobody on the list, nothing of Google's.
- **The PIN stays while the switch is on.** Settings refuses to remove it. When its file is deleted by hand (the way back from a forgotten PIN), nobody is signed in from that moment, the port
  closes within seconds and the switch goes off. The next PIN does not turn it on again: an admin does.
- **An update opens nothing by itself.** A switch that an older version saved counts only where `OUTSIDE=1` is still in the file and there is a PIN. Everywhere else it goes off once, and the
  page says why. What was typed stays.
- **`OUTSIDE=0` forbids it**, and so does any word that is no yes. Turning it off works then too. `OUTSIDE=1` does nothing any more. `OUTSIDE_PORT` stays.
- **Home's port stays strict** once the switch was used, whatever the file says. A server where it never was on is as before, also after a switch "off" that changes nothing.
  So a server where it was used under 26.22 and the line taken out since is strict again from this version on: the way back is in the guide.

## Changes
- `server/signin.py`: `is_on` is the one question whether the port may be open; `carry_over`, `without_a_pin`, `why_off`.
- `server/door.py`: `start` with the server; a look every two seconds while the port is open.
- `server/admins.py`: the first PIN turns a left switch off, or is not set; no removing while the switch is on.
- `GET /api/outside` has `forbidden` and `why`, and without a PIN only those with `on` and `pin`; everything else under it answers 409 then, except turning it off.
- Settings > Outside, the guide (its first lines say how far it was tried), `CLAUDE.md`.
- The list of browsers names Chrome, Firefox and Edge on an iPhone by their own names.

## Verification
- `tests/test_outside_switch.py`: each case above, a write that fails, a data folder that is away for a moment, a PIN file that cannot be read.
- Page tests: first a PIN; closed by an update; forbidden by the file.
- Tried on an empty server: refused without a PIN, open with one, closed two seconds after the PIN's file was deleted.

## Files modified
- `server/config.py`, `server/signin.py`, `server/door.py`, `server/admins.py`, `server/handler.py`, `server.py`, `static/js/outside.js`, `static/index.html`, `docs/listen-from-outside.md`,
  `CLAUDE.md`, `tests/`
