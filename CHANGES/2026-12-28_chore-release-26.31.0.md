# Release 26.31.0

## Intent
An invitation can be taken by 8 typed digits. **Prompts summary:** prepare the release with only this in it; it goes out once a client has tried it against this very code.

## Design
- 26.31.0: something new is in it (`code` in `/api/outside/reserve`, `typed_code` in `/api/hello`), so the second number goes up.
- Kind: normal.
- **Stored data:** no table, file or field changed. The code to type is in memory only. The API only got additions. Going back to 26.30.0 needs nothing.
- An invitation that is open while the server updates ends, as at every restart: the page offers a new code.
- The port for outside refuses the typed code. Nothing is open there that was closed.
- The button for invitations shows only once a client that can use one was at the server, so the notes say it in one neutral line, as before.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again.

## Verification
- The Python suite on the code of this release.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.31.0.md`, `.claude-plugin/plugin.json`
