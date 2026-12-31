# Release 26.43.0

## Intent
Likes, bookmarks and the sound quality of episodes, and the faults found by reading the whole code. **Prompts summary:** bundle the likes and the bookmarks in one release; the queue with episodes waits until it can be seen.

## Design
- 26.43.0: something new is in it, so the second number goes up.
- Kind: normal, additions only.
- The player for a queue with episodes was taken out again before (its own pull request): the files are those of the commit before it. It comes back after this release.
- **Stored data:** a table with the likes of episodes and one with the bookmarks. Going back to 26.42.0 needs nothing: it runs on with them and leaves them alone.
- The API got additions only.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- An invented library with an invented podcast: started with 26.42.0, with this code, with 26.42.0 and with this code again. The same albums, like, tag, podcast, place in an episode and like of an episode. A bookmark was not part of that trial.
- An update while music plays, with real servers and pretend players: from 26.39.0 and from 26.42.0, on a player that chains tracks, on one that does not, and with Repeat one. The next track starts each time; with 26.42.0 restarted by itself it does not.
- The same updates with a browser that plays: playing it goes on, paused it stays paused, with its queue and place.
- Not tried: a real player, a phone, and a NAS.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.43.0.md`, `.claude-plugin/plugin.json`
