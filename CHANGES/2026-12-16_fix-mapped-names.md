# fix: data follows names with a "?" or a space at the end, from a Mac to a NAS

## Intent
After the move to the NAS, one album of 1272 had lost its play: its folder's name ends with a space.

Prompts summary:
- "replace what is on the nas be dev server data", "Uploaded, restore it".

## Design
- Windows does not allow some characters in a name. macOS stores them on an SMB share as private characters (U+F020 to U+F029) and
  shows the original ones; the NAS itself sees the private ones. Comparing names now takes both for the same, beside the two
  spellings of accents. The data follows at the next scan, as for accents: nothing is deleted, files are not touched.
- A name can be plain ASCII on the Mac, so plain names are compared too, only when something is missing.

## Changes
- `server/spelling.py`, `server/database.py` (a saved queue)
- Version 0.9.3: `plugin.json`, the compose file, the guides and the skills.

## Verification
- `tests/test_spelling.py`: both directions, a plain name, the ten characters.
- On a copy of the Mac's own data: nothing changes. With that album named as on the NAS: its play and its info are attached
  again (308 to 309 plays, 1271 to 1272 albums with info).
- Full Python suite: 385 OK.

## Files modified
- `server/spelling.py`, `server/database.py`, `tests/test_spelling.py`, and the files that name the version
