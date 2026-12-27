# Release 26.27.0

## Intent
The page for listening away from home is called Wax Everywhere. **Prompts summary:** prepare the next release as a draft, with its notes to be read, and stop there.

## Design
- 26.27.0: something new is in it, so the second number goes up.
- Kind: normal. This version can go back to 26.26.0. `data/devices.json` gets a part of its own for devices that a person let in; 26.26.0 leaves it alone and lets none of them in.
  It does not know them either: its Remove and Remove all do not reach them, and they are in again after the next way forward. Who wants one out for good removes it
  in 26.27.0, or takes the person off the list.
- The Base stays base-2026.1.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing changed.

## Verification
- With an invented library and the port for outside open: from 26.26.0 to this code, back, and forward again. The albums, a like, the open port and the devices that were let in were there each time.
  A device that a person let in is out after going back, and in again after the next way forward. Nothing was wrong in the log.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.27.0.md`, `.claude-plugin/plugin.json`
