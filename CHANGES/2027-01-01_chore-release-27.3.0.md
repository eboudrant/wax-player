# Release 27.3.0

## Intent
Prompts summary: prepare the next release, with the AAC files of iTunes and others.

## Design
A normal release: the Base stays base-2026.1, and no data is moved (a new table in `library.db` for the files that are left out). The first line says that the
library can grow by itself after the update. `labels_turn`, for other clients, is in it (`2027-01-01_feat-labels-turn.md`) and not in the notes, as nobody notices it.
"Bug fixes": the place of an episode after a restart, the disc number of old MP3s, the numbers of a series when a cover is looked for.

## Changes
- `server/releases/27.3.0.md`, one line for each change.
- The version in `plugin.json`.
- The list of certified devices was asked for: nothing changed.

## Verification
- The tests of the notes, the versions and the plugin.
- A dry run of `release.yml` before the release.

## Files modified
`server/releases/27.3.0.md`, `.claude-plugin/plugin.json`
