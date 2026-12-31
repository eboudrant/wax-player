# Release 26.46.0

## Intent
Bookmarks as dots, 10 seconds that add up, the way from a track to its album, compressed music as a setting, the server's log, the jam (off at first).
**Prompts summary:** the owner asked for each of them, for the jam in this release, and for notes that are "super concise", one line for each change at most.

## Design
- 26.46.0: something new is in it, so the second number goes up. Released in the new year (UTC) it is 27.1.0.
- Kind: normal, additions only.
- **Stored data:** no new table and no new column. New is the folder `data/log` (7 days, in no backup): it stays behind when somebody goes back, harmless. Going back to 26.45.0 needs nothing. Compressed music stays on where it is on, and off elsewhere.
- The jam is there with its switch off, on a new server, an updated one and after an older backup.
- The release notes have one line of 60 characters at most for each change, from this version on. An entry is a title without a text: the versions that are out show it as well.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes, their guide and the rule in `server/releasenotes.py`; the window leaves out an empty text. The plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- An update from 26.45.0 while music plays, and back, with real servers and pretend players: on a player that chains tracks, on one that does not, and with Repeat one.
  The music goes on, the next track starts, no error in the logs. Compressed music keeps its place both ways.
- Not tried: a real player, a phone, and a NAS.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.46.0.md`, `server/releasenotes.py`, `docs/release-notes.md`, `static/js/release-notes.js`, `tests/test_releasenotes.py`, `CLAUDE.md`, `.claude-plugin/plugin.json`
