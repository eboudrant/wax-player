# Release 26.21.0

## Intent
Black hifi without stripes, and the port for outside, closed. **Prompts summary:** the notes of the next version, as a draft, saying plainly that outside is closed until somebody opens it, and that the port for home must never be led there.

## Design
- 26.21.0: the port for outside is new, so the second number goes up.
- Kind: normal. Nothing has to be done by hand, and nothing opens by itself: without `OUTSIDE=1` there is no second port and no such page in Settings. The Base stays base-2026.1: the image's files are the same.
- Outside is under "Getting ready", without a link to the guide: nobody has tried it with Google, a real proxy or a phone away from home yet.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing changed.

## Verification
- With an invented library, from 26.20.0 to this version and back, several times. Albums, a like, a tag and two profiles were the same each time, with nothing wrong in the log.
- Without `OUTSIDE=1`: no second port, and home answers as before. With it: the port opens with the switch and asks for the sign-in, and home's port refuses who comes from outside.
- Back in 26.20.0 with `OUTSIDE=1` left there: the second port is closed, the rest works. Here again, it is as it was set up.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.21.0.md`, `.claude-plugin/plugin.json`
