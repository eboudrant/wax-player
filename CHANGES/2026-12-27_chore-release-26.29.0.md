# Release 26.29.0

## Intent
Playlists away from home, and corrections. **Prompts summary:** prepare the next release as a draft, with its notes to be read, and stop there.

## Design
- 26.29.0: something new is in it, so the second number goes up.
- Kind: normal, if the owner agrees.
- **What opens outside:** the addresses of playlists, for who is signed in and for their own profile only: whoever is let in can read, change and delete those, without another setting. Nothing else is open that was closed.
- **Stored data:** nothing changed, no table, no field. The API has the same addresses and fields; `playlists` is now also told outside in `/api/hello`. Going back to 26.28.1 needs nothing.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- The whole Python suite and all page tests on the code of this release.
- Playlists from outside, tried in a real browser through an https proxy on the same machine, with invented music: 9,000 tracks saved in parts, also at 6 KB a second and
  with answers lost; tracks moved and taken out quickly on a slow line; a move that never arrived; an error page of the proxy; playing on from track to track; signed out in the
  middle. The page and the server had the same list each time. Not tried: a proxy or a tunnel of a maker, HTTP/2, and a real phone.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.29.0.md`, `.claude-plugin/plugin.json`
