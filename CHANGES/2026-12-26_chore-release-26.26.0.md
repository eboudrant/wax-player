# Release 26.26.0

## Intent
The code of an invitation has a form of its own, and a device can tell at home that this is its server. **Prompts summary:** prepare the release with both; the notes are one neutral line.

## Design
- 26.26.0: something new is in it, so the second number goes up.
- Kind: normal. This version can go back to 26.25.0. `data/devices.json` gets one more value for each device; 26.25.0 does not use it.
- An invitation that is open while the server updates ends, as at every restart: the page offers a new code.
- The invitations are not in the release notes yet, and the proof at home is not either: nobody sees it.
- The Base stays base-2026.1.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing changed.

## Verification
- With an invented library and the port for outside open: from 26.25.0 to this code, back, and forward again. The albums, a like, the open port and a device that was let in were there each time.
  One that took its invitation at home came in after the update. A code from before the update is refused, a new one lets a device in. The proof was right after each way forward. Nothing was wrong
  in the log.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.26.0.md`, `.claude-plugin/plugin.json`
