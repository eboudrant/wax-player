# fix: data follows names with a "?" or a space at the end, from a Mac to a NAS; two servers side by side

## Intent
After the move to the NAS, one album of 1272 had lost its play: its folder's name ends with a space.

Prompts summary:
- "replace what is on the nas be dev server data", "Uploaded, restore it", "Keep it running" (the server on the Mac).

## Design
- Windows does not allow some characters in a name. macOS stores them on an SMB share as private characters (U+F020 to U+F029) and
  shows the original ones; the NAS itself sees the private ones. Comparing names now takes both for the same, beside the two
  spellings of accents. The data follows at the next scan, as for accents: nothing is deleted, files are not touched.
- A name can be plain ASCII on the Mac, so plain names are compared too, only when something is missing.

- **Two servers in one house** can have the same device selected. A server told its own music by the port alone, which is the same
  on both; after a restore they even have the same queue. It looks at the address too now: what the other one plays is another
  source, and this server sends nothing to the device.

## Changes
- `server/player.py` (`_is_our_host`), `server/upnp/ssdp.py` (`own_ips`)
- `server/spelling.py`, `server/database.py` (a saved queue)
- Version 0.9.3: `plugin.json`, the compose file, the guides and the skills.

## Verification
- `tests/test_spelling.py`: both directions, a plain name, the ten characters.
- On a copy of the Mac's own data: nothing changes. With that album named as on the NAS: its play and its info are attached
  again (308 to 309 plays, 1271 to 1272 albums with info).
- `tests/test_player_logic.py`: the same track of the same queue from another address; it fails on the old code.
- `tests/test_discogs.py`: one test replaced `time.sleep` for every thread, and failed in CI when another test's thread was still
  waiting. It replaces only the module's own clock now.
- Full Python suite: 386 OK.

## Files modified
- `server/spelling.py`, `server/database.py`, `server/player.py`, `server/upnp/ssdp.py`, `tests/test_spelling.py`,
  `tests/test_player_logic.py`, `tests/test_discogs.py`, and the files that name the version
