# Release 26.16.0

## Intent
The first release from this repository. **Prompts summary:** go on with the release once the repository is public and the signing key is in it.

## Design
- 26.16.0 and not 26.15.1: there is something new (likes on every screen at once, Now Playing on a phone turned sideways).
- Its signed list follows the one of 26.15.0 in `tools/last-release/`, so installed servers take it as any other version.
- Kind: normal. Nothing has to be done by hand, and the Base stays base-2026.1.

## Changes
- The release notes, the plugin's version, the list of certified devices looked at again.

## Verification
- All tests. The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.16.0.md`, `.claude-plugin/plugin.json`
