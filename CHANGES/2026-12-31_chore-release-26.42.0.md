# Release 26.42.0

## Intent
Waveform and VU meters of new episodes before their first play. **Prompts summary:** release what is on `main`.

## Design
- 26.42.0: something new is in it, so the second number goes up.
- Kind: normal, additions only.
- **More is downloaded without a play:** once for each new episode of a podcast that a follower listened to in the last 40 days, with limits. The notes say it, and that the publisher counts it.
- **Stored data:** six columns more for an episode, a table with the last day somebody listened to a podcast, and one that counts what was begun.
- Going back to 26.41.0 needs nothing: it runs on with them.
- The API got additions only: the sound quality of an episode's file. The page does not show it yet, so the notes leave it out.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- An invented library with an invented podcast: started with 26.41.0, with this code, with 26.41.0 and with this code again. The same albums, like, tag, podcast and place in its episode.
- Not tried: a real player, a phone, and a NAS.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.42.0.md`, `.claude-plugin/plugin.json`
