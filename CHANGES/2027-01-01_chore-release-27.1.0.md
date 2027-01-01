# Release 27.1.0

## Intent
Prompts summary: one release for the dates of episodes and the new look of short messages, with the room they were given last. It is the first of 2027, so app-2027.1.

## Design
A normal release: the Base stays base-2026.1, and no data is moved. The start in parts (`2026-12-31_feat-start-in-parts.md`) is in it and not in the
notes, as nobody notices it. The image's update test, with its way back after a broken version, ran on it.

## Changes
- `server/releases/27.1.0.md`, one line for each change.
- The version in `plugin.json`.
- The list of certified devices was asked for: nothing changed.

## Verification
- The tests of the notes, the versions and the plugin.
- A dry run of `release.yml` before the release.

## Files modified
`server/releases/27.1.0.md`, `.claude-plugin/plugin.json`
