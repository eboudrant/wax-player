# Release 26.44.0

## Intent
Episodes of podcasts in the queue and in playlists. **Prompts summary:** "and add to playlist", and to have it soon.

## Design
- 26.44.0: something new is in it, so the second number goes up. Released in the new year (UTC) it is 27.1.0.
- Kind: normal, additions only.
- **Stored data:** no new table and no new column. Going back to 26.43.0 needs nothing: it shows an episode in a playlist as a track whose file is gone, plays the others and keeps the line; a queue with an episode in it stays as it is.
- The API got additions only (`episodes_in_lists` in `/api/hello`).
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- What a data folder needs, also in the guide for other machines, the compose file's comment and the skill for a server that is installed.
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- An update from 26.43.0 while music plays, with real servers and pretend players: on a player that chains tracks, on one that does not, and with Repeat one. The next track starts each time. The same with a browser that plays: playing it goes on, paused it stays paused.
- A playlist and a queue of songs and an episode, made with this code, opened with 26.43.0 and with this code again: nothing is lost, no error in the logs.
- Not tried: a real player, a phone, and a NAS.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.44.0.md`, `.claude-plugin/plugin.json`
- `docs/install.md`, `docker-compose.synology.yml`, `skills/set-up-wax-player/SKILL.md`
