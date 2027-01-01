# Release 27.2.0

## Intent
Prompts summary: a release for the weekend with the track titles from online and the waveform that grows, for the next episode.

## Design
A normal release: the Base stays base-2026.1, and no data is moved (a new table for the track titles). `library_turn`, for other clients, is in it
(`2026-12-31_feat-library-news.md`) and not in the notes, as nobody notices it.

## Changes
- `server/releases/27.2.0.md`, one line for each change.
- The version in `plugin.json`.
- The list of certified devices was asked for: nothing changed.

## Verification
- The tests of the notes, the versions and the plugin.
- A dry run of `release.yml` before the release.

## Files modified
`server/releases/27.2.0.md`, `.claude-plugin/plugin.json`
