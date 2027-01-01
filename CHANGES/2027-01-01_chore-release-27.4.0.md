# Release 27.4.0

## Intent
Prompts summary: the order of the profiles and the waveform of .m4a episodes, soon.

## Design
A normal release: the Base stays base-2026.1, and no data is moved (a new column for the place of a profile, which versions before it leave alone).
"Bug fixes": an episode whose publisher's line breaks, and tidier requests (`2027-01-01_fix-tidier-requests.md`).

## Changes
- `server/releases/27.4.0.md`, one line for each change.
- The version in `plugin.json`.
- The list of certified devices was asked for: nothing changed.

## Verification
- The tests of the notes, the versions and the plugin.
- A dry run of `release.yml` before the release.

## Files modified
`server/releases/27.4.0.md`, `.claude-plugin/plugin.json`
