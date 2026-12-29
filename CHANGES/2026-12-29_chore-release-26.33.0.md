# Release 26.33.0

## Intent
Discs grouped at once, devices that are not used any more, and rare faults of backups, of restoring and of Tidy up. **Prompts summary:** the owner saw the two entries of the notes, was told of the line about backups, and said yes to the release once the corrections are checked.

## Design
- 26.33.0: something new is in it, so the second number goes up.
- Kind: normal.
- **Stored data:** no table and no file changed, nor the format of a backup. Going back to 26.32.0 needs nothing. That version refuses a backup made by this one, as always with a newer one.
- The API only got additions, at home only: `idle` for each line of `/api/outside`, and `POST /api/outside/idle/remove`. At the port for outside a device that is not let in may still sign itself out.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.
- `README.md`: where the backup before a new version is when the chosen folder is away.

## Verification
- The Python suite on the code of this release.
- Real servers on invented music: backups made by 26.32.0 restored by this code, and the other way round.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.33.0.md`, `.claude-plugin/plugin.json`, `README.md`
