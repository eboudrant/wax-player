# The way back after a large change

## Intent
Prompts summary: whoever goes back to an older version after a large change should be able to take their newest backup along.

## Design
- A backup says the oldest version that understands its data ("reads_from" in its manifest). A server takes the backup of a newer version only when that is not later than itself. Without that line, or with
  anything else in it, it refuses as before. Data of a later kind (`user_version`) is refused whatever the manifest says.
- Data that a newer version has written in gets no such line from an older one: it cannot know who else understands it (each released version notes itself in the settings at its first start, `data_newest`).
- The library in a newer version's backup (only there when asked for) is left out: the one that is here stays, and the next scan groups it anew.
- Who changes how data is kept decides in the same commit who can still read it: `tests/data-shape.json` holds the tables and that version together.

## Verification
- `tests/test_backup.py`.

## Files modified
`server/backup.py`, `tests/test_backup.py`, `tests/data-shape.json`
