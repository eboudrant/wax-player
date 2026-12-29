# Release 26.34.0

## Intent
Albums of many discs show one disc at a time, and several albums can be one disc. **Prompts summary:** the owner asked for both, approved the drawings and the plan, and wanted one release for the two.

## Design
- 26.34.0: something new is in it, so the second number goes up.
- Kind: normal.
- **Stored data:** one new table in `user.db`, `album_set_tracks`; nothing else changed. Going back to 26.33.0 needs nothing: it shows a set made one disc as discs, and deletes nothing. That version refuses a backup made by this one, as always with a newer one.
- The API only got additions: the tracks and `merged` in `/api/sets` and its draft, `merged` on an album's page, and `one_disc` in what `/api/hello` can. Changing a set stays at home only.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again.

## Verification
- The Python suite on the code of this release.
- Real servers on invented music: this code, then 26.33.0 on the same data, then this code again; and a backup brought back. Also data of 26.17.0 taken to this code and back.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.34.0.md`, `.claude-plugin/plugin.json`
