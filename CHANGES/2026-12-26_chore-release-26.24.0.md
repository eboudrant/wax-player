# Release 26.24.0

## Intent
What was corrected after listening from outside was tried for the first time, and one button that signs everybody out.
**Prompts summary:** a release now, with what is merged; the second half of the invitations comes with the one after it.

## Design
- 26.24.0: something new is in it, so the second number goes up.
- Kind: normal. What is stored stays the same but for a new file, `data/devices.json`, which is only made when a device is let in. This version can go back to 26.23.0.
- A device can be let in by an invitation since this version. The button for it shows only once a client that can scan was at the server, so the release notes
  do not speak of it yet.
- The Base stays base-2026.1.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing changed.

## Verification
- With an invented library and the port for outside open: from 26.23.0 to this code, back, and forward again. The album was there and the port open each time.
  A device that was let in is refused by 26.23.0, without being told to forget its key, and is in again afterwards. Nothing was wrong in the log.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.24.0.md`, `.claude-plugin/plugin.json`
