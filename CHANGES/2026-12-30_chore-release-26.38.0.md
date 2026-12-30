# Release 26.38.0

## Intent
Podcasts as an experiment, a page that opens faster, folders that show what was searched for. **Prompts summary:** one release with what is on `main`, as a normal update.

## Design
- 26.38.0: something new is in it, so the second number goes up.
- Kind: normal.
- **Podcasts** are off until an admin turns them on. While they are off, nothing is answered about them, fetched or played.
- **Stored data:** one new table each: `album_labels` in `user.db`, filled slowly in the background from MusicBrainz, and `podcast_pictures` in `library.db`, empty while podcasts
  are off. Nothing that is there changes.
- **Asked outside:** the labels take one more request to MusicBrainz for each album that is matched there, with the album's number and nothing else. With `METADATA_ONLINE=0` nothing is asked.
- Going back to 26.37.0 needs nothing: that version leaves the new tables alone.
- The API got additions only.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- An invented library: started with 26.37.0, with this code and with 26.37.0 again. The same albums, likes and tags.
- Not tried: a real podcast, and the labels on a running server with a real library.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.38.0.md`, `.claude-plugin/plugin.json`
