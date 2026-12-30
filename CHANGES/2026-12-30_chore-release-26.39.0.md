# Release 26.39.0

## Intent
Shorter titles and a waveform for podcast episodes, and a page that opens faster. **Prompts summary:** one release with what is on `main`, as a normal update.

## Design
- 26.39.0: something new is in it, so the second number goes up.
- Kind: normal.
- **Podcasts** stay an experiment that is off until an admin turns it on.
- **Stored data:** one new table in `library.db`, `podcast_outlines` (the waveforms), empty until an episode is played. `user.db` gets nothing new. Nothing that is there changes.
- **Asked outside:** once an episode has played for half a minute at home, for somebody who follows its podcast and not in private listening, its whole file is fetched a second
  time, at 4 Mbit/s at most and 3 GB a day, and deleted after its waveform is made. Its publisher sees two downloads. Nothing of it while podcasts are off or with `METADATA_ONLINE=0`.
- Going back to 26.38.0 needs nothing: that version leaves the new table alone.
- The API got additions only: `short_title`, `waveform`, and a line `episode` for the outbox, with which a client tells later how far somebody got.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- An invented library: started with 26.38.0, with this code and with 26.38.0 again. The same albums, likes and tags.
- The waveform's tests ran in the image, with its own ffmpeg.
- Not tried: a real podcast on a real player, and the waveform on a NAS.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.39.0.md`, `.claude-plugin/plugin.json`
