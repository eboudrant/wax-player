# Release 26.28.1

## Intent
Corrections only, the volume first. **Prompts summary:** prepare the next release as a draft, with its notes to be read, and stop there.

## Design
- 26.28.1: nothing new is in it, so the third number goes up.
- Kind: normal.
- **Stored data:** nothing changed, no table, no field. The API has the same addresses and fields. One answer is new: a jump in Up next to a track that is gone meanwhile is refused, where another track played before. Going back to 26.28.0 needs nothing.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again.

## Verification
- All page tests and the whole Python suite on the code of this release.
- Not tried: a real phone, a NAS, a player on the network.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.28.1.md`, `.claude-plugin/plugin.json`
