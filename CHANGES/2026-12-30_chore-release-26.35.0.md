# Release 26.35.0

## Intent
The new icon and name, the theme Wax, and the corrections of the scan, of renamed folders and of restoring. **Prompts summary:** the notes in plain words, prepared for the owner to read before the release.

## Design
- 26.35.0: something new is in it, so the second number goes up.
- Kind: normal.
- **Stored data:** one new column in `library.db` (`tracks.cue`), which is made again from the files at any time; nothing in `user.db` changed. The first scan groups all albums again, once.
- Going back to 26.34.0 needs nothing: its scan shows the albums as it did before. Who had chosen the theme Wax sees Black hifi there, and Wax again after the next update.
- The API only got additions.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- A large library's data, copied: 26.34.0's scan, then this code's. The same albums, likes, tags, plays and covers.
- On invented music: 26.34.0, this code, 26.34.0, this code again, on the same data. An album of two discs without tags becomes one with its like, and keeps it on the way back and forth.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.35.0.md`, `.claude-plugin/plugin.json`
