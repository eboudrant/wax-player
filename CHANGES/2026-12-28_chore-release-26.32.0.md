# Release 26.32.0

## Intent
Four boxes for the admin PIN, new music that shows when it should, and the last button that counts while a player wakes up. **Prompts summary:** the owner read the notes and said yes to the release.

## Design
- 26.32.0: something new is in it, so the second number goes up.
- Kind: normal.
- **Stored data:** no table changed. `admin.json` says besides whether the PIN has exactly 4 digits. Going back to 26.31.0 needs nothing: that version leaves it aside.
- The API only got an addition: `four_digits` in `admin`, at home only.
- The Base stays base-2026.1: nothing of the image or the launcher changed.
- Pause while a player wakes up was tried on a pretend player only.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- The Python suite on the code of this release.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.32.0.md`, `.claude-plugin/plugin.json`
