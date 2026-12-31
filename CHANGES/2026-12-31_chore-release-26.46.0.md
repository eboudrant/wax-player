# Release 26.46.0

## Intent
Bookmarks as dots, 10 seconds that add up, the way from a track to its album, compressed music as a setting, the server's log. **Prompts summary:** the owner asked for each of them.

## Design
- 26.46.0: something new is in it, so the second number goes up. Released in the new year (UTC) it is 27.1.0.
- Kind: normal, additions only.
- **Stored data:** no new table, no new column and no new setting. Going back to 26.45.0 needs nothing. Compressed music stays on where it is on, and off elsewhere.
- The jam is in the code and shut (`jam.BUILT` is False), as in 26.45.0.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- An update from 26.45.0 while music plays, and back, with real servers and pretend players: on a player that chains tracks, on one that does not, and with Repeat one.
  The music goes on, the next track starts, no error in the logs. Compressed music keeps its place both ways.
- Not tried: a real player, a phone, and a NAS.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.46.0.md`, `.claude-plugin/plugin.json`
