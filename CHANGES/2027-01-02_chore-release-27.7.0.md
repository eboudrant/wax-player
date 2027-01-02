# Release 27.7.0

## Intent
Prompts summary: a Python release from today's main, as soon as its checks are done.

## Design
A normal release: the Base stays base-2026.1, and the data keeps its format.
What only the Kotlin server has is asleep here: lyrics, hidden labels, an order of one's own, all bookmarks, the sound quality in the player, the memory chart.

## Changes
- `server/releases/27.7.0.md`, one line for each change.
- The version in `plugin.json`.
- The list of certified devices was checked: nothing changed.

## Verification
- The tests of the notes, the versions and the plugin.
- A dry run of `release.yml` before the release: it has new steps since 27.6.0.
- An update from 27.6.0 by the button, back and forward again, with a backup restored.

## Files modified
`server/releases/27.7.0.md`, `.claude-plugin/plugin.json`
