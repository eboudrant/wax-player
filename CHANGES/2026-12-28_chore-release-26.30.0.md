# Release 26.30.0

## Intent
Up next acts on the very track that was tapped, and corrections. **Prompts summary:** prepare the next release as a draft, with its notes to be read, and stop there.

## Design
- 26.30.0: something new is in it (`entry` for a line of the queue, `queue_entries` in `/api/hello`), so the second number goes up.
- Kind: normal, if the owner agrees.
- **Stored data:** no table and no field changed. A backup may hold a few more pictures. The API only got additions. Going back to 26.29.0 needs nothing.
- Nothing is open to the outside that was closed.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again.

## Verification
- The Python suite on the code of this release, with everything that the notes name.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.30.0.md`, `.claude-plugin/plugin.json`
