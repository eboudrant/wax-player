# Release 26.28.0

## Intent
Playlists, and corrections for music that plays in a browser. **Prompts summary:** prepare the next release as a draft, with its notes to be read, try the playlists by hand first, and stop there.

## Design
- 26.28.0: something new is in it, so the second number goes up.
- Kind: normal, to be confirmed by the owner before the release.
- **Stored data:** two new tables in `user.db` (`playlists`, `playlist_tracks`) and one in `library.db` (`read_tracks`, what files were before a scan reads them again). Nothing that is there is changed.
  In Docker the data is backed up before the new version opens it, as at each update.
- **Going back to 26.27.0** works: it leaves the new tables alone and shows no playlists. They are there again after the next way forward, and their lines follow what the older version saw moved.
- The Base stays base-2026.1: nothing of the image or the launcher changed.
- The notes say nothing of what is only for people who work on wax-player: tidier checks, old tools.
- To merge after the pull request on the bar that goes back, which the notes name.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing changed.

## Verification
- With an invented library of silent files: from 26.27.0 to this code, back, and forward again. The likes and a playlist with the same song twice were there each time, also after an album's folder was renamed while
  26.27.0 ran. A backup was made at each change of version.
- The playlists in a real browser, at a phone's width: made, named with characters of HTML, filled from an album, played, a line removed and put back, one moved by its handle, saved from Up next,
  deleted and brought back. One playlist's page looked at on a desktop's width.
- The server started again while a playlist played in the browser: the music went on. The page closed for more than two minutes and opened again: the track was paused at its place, and Play went on from there.
- Not tried: a real phone, a NAS, a player on the network.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.28.0.md`, `.claude-plugin/plugin.json`
