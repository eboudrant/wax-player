# Release 26.41.0

## Intent
VU meters for the episodes of podcasts. **Prompts summary:** release what is on `main`.

## Design
- 26.41.0: something new is in it, so the second number goes up.
- Kind: normal, additions only.
- **More is downloaded once:** an episode that has a waveform from before is fetched again at its next play at home, so the notes say it.
- **Stored data:** no new table. A new folder `episode-meters` in the data, 50 MB at most, in no backup.
- Going back to 26.40.0 needs nothing: it leaves that folder alone.
- The API got additions only: `meters` and `meters_coming` of an episode that plays, and its `/meters`.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- An invented library: started with 26.40.0, with this code and with 26.40.0 again. The same albums, like and tag.
- Not tried: a real player, a phone, and how long a NAS takes to make the levels.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.41.0.md`, `.claude-plugin/plugin.json`
