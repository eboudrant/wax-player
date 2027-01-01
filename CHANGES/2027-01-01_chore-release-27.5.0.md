# Release 27.5.0

## Intent
Prompts summary: the smooth waveform, the debug access and the corrections, today.

## Design
A normal release: the Base stays base-2026.1, and no data is moved.
The debug access (`docs/debug-mcp.md`) is off as long as nobody turns it on in the container's settings.
"Bug fixes": the small faults of 308, a device whose profile is gone (311) and two browsers at the same moment (313).

## Changes
- `server/releases/27.5.0.md`, one line for each change.
- The version in `plugin.json`.
- The list of certified devices was asked for: nothing changed.

## Verification
- The tests of the notes, the versions and the plugin.
- A dry run of `release.yml` before the release.

## Files modified
`server/releases/27.5.0.md`, `.claude-plugin/plugin.json`
