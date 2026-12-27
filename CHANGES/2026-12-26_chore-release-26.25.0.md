# Release 26.25.0

## Intent
Browsers keep to https at the address for outside, and whoever comes from home to outside is let play. **Prompts summary:** a release with what is merged; the notes speak of https and of the repairs.

## Design
- 26.25.0: something new is in it, so the second number goes up.
- Kind: normal. This version can go back to 26.24.0. `data/devices.json` gets a list of those who took an invitation at home and have not been outside yet: 26.24.0 does not read it, and drops it when it writes that file.
- The invitations are not in the release notes yet: the button shows only once a client that can scan was at the server.
- The Base stays base-2026.1.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing changed.

## Verification
- With an invented library and the port for outside open: from 26.24.0 to this code, back, and forward again. The album, the open port and a device that was let in were there each time. One that
  took its invitation at home came in after all of it. Playing at home and then outside is refused by 26.24.0 and works here. Nothing was wrong in the log.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.25.0.md`, `.claude-plugin/plugin.json`
