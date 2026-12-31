# Release 26.45.0

## Intent
The new list of tracks, and small corrections. **Prompts summary:** the owner decided the list and its moving speaker, and asked for the release.

## Design
- 26.45.0: something new is in it, so the second number goes up. Released in the new year (UTC) it is 27.1.0.
- Kind: normal, additions only.
- **Stored data:** no new table and no new column. A saved queue has one field more, which 26.44.0 passes over: going back needs nothing.
- Songs that take turns, the jam and its guests are in the code and shut (`jam.BUILT` is False): nobody can turn them on, and the notes do not speak of them.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.
- These are the 31st notes, and the app reads the newest 30: the test now asks for those, as meant.

## Verification
- An update from 26.44.0 while music plays, and back, with real servers and pretend players: on a player that chains tracks, on one that does not, and with Repeat one.
  The music goes on, the next track starts, no error in the logs. The jam does not show.
- Not tried: a real player, a phone, and a NAS.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.45.0.md`, `.claude-plugin/plugin.json`, `tests/test_releasenotes.py`
