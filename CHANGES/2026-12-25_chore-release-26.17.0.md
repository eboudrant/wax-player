# Release 26.17.0

## Intent
The cover's colour in the player and the admins' PIN reach the servers in use. **Prompts summary:** yes to preparing the release.

## Design
- 26.17.0: there is something new, so the second number goes up.
- Kind: normal. Nothing has to be done by hand: without a PIN nothing changes, and the colours can be turned off. The Base stays base-2026.1.

## Changes
- The release notes, the plugin's version, the list of certified devices looked at again.
- The test of the notes knows a setting whose name has an apostrophe.

## Verification
- All tests. The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.17.0.md`, `.claude-plugin/plugin.json`, `tests/test_releasenotes.py`
