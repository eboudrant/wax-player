# Release 26.22.0

## Intent
What a scan left out, a way to ask for help, copy buttons that work at home, and what the first try of the sign-in for outside showed. **Prompts summary:** let's plan for a release today for the server and web part, with security in mind.

## Design
- 26.22.0: something new is in it, so the second number goes up.
- Kind: normal. Nothing has to be done by hand, and what is stored stays the same. The Base stays base-2026.1: the image's files are the same.
- Outside stays under "Getting ready", closed without `OUTSIDE=1`: it has been tried with the real sign-in from a computer, not yet with a phone away from home.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing changed.

## Verification
- With an invented library, from 26.21.0 to this version and back, three times, with and without `OUTSIDE=1`: the album, a like, a tag and two profiles were the same each time, the second port stayed closed, and nothing was wrong in the log.
- The changes for outside ran on a computer at home, behind a tunnel, with the real sign-in.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.22.0.md`, `.claude-plugin/plugin.json`
