# Release 26.20.0

## Intent
The page that no longer loads again under a finger, the admin that may be any profile, and home that always keeps its share, reach the servers in use. **Prompts summary:** the notes of the next version, as a draft.

## Design
- 26.20.0: the admin that may be any profile and the waveform made ahead for a client are new, so the second number goes up. It was drafted as 26.19.1 while there were only fixes.
- Kind: normal. Nothing has to be done by hand. The Base stays base-2026.1: the image's files are the same.
- The page that is open during this update is still the one from before, so it loads again the old way once more. The notes say so.
- Not in the notes: a smaller copy that is not ready is answered sooner (the client asks again, as before), and the right reason for a device that has just gone.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing changed.

## Verification
- All the Python tests. How the data is written did not change since 26.19.0, only that a change that fails is taken back, so the way there and back was not tried again. The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.20.0.md`, `.claude-plugin/plugin.json`
