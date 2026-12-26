# Release 26.23.0

## Intent
The switch for listening from outside is in Settings now, without a line in the project's file, and one queue for all goes back to the device that plays it. **Prompts summary:** the switch in Settings
instead of the flag is for the next release, together with the queue and the volume.

## Design
- 26.23.0: something new is in it, so the second number goes up.
- Kind: normal. What is stored stays the same, and this version can go back to 26.22.0. A door for outside that was open without an admin PIN closes with it: the notes say so. The Base stays base-2026.1.
- Outside leaves "Getting ready": it has been tried with the real sign-in and a Cloudflare Tunnel, from a computer and from a phone away from home. The guide says that this is the one way tried so far.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing changed.

## Verification
- With an invented library, from 26.22.0 to this version and back, twice, in four homes: the port for outside never used; open with a PIN; open without one; its line taken out with the switch left on. The
  album, a like, a tag and two profiles were the same each time, the port was open only in the second, and nothing was wrong in the log.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.23.0.md`, `.claude-plugin/plugin.json`
