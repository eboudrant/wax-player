# The way back after a large change

## Intent
Prompts summary: whoever goes back to an older version after a large change should be able to take their newest backup along, and a page should be able to say which version to go back to.

## Design
- A backup says the oldest version that understands its data ("reads_from" in its manifest). A server takes the backup of a newer version only when that is not later than itself. Without that line, or with
  anything else in it, it refuses as before. Data of a later kind (`user_version`) is refused whatever the manifest says.
- Who changes how data is kept decides in the same commit who can still read it: `tests/data-shape.json` holds the tables and that version together.
- The signed list of a release names the last release that runs in the image before its own ("way_back"). `make_release.py` finds it by itself, from the list of the release before, and carries it along. The
  page's side takes it only from a list whose signature is good, whole or not at all. The launcher is unchanged and reads the list as before.
- Nothing of it is shown yet.

## Verification
- `tests/test_backup.py`, `tests/test_updates.py`, `tests/test_launcher.py`.

## Files modified
`server/backup.py`, `server/updates.py`, `tools/make_release.py`, `tests/`
