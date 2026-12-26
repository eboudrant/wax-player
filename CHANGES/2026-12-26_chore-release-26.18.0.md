# Release 26.18.0

## Intent
Pause and play without an error, the pause button that changes at once, and the clearer track rows reach the servers in use. **Prompts summary:** yes to preparing the release.

## Design
- 26.18.0: there is something new, so the second number goes up.
- Kind: normal. Nothing has to be done by hand. The Base stays base-2026.1: the image's files are the same. Node and Ubuntu went up for GitHub's checks only.
- Not in the notes, as nobody sees it yet: a client can tell likes, tags and listens later; the times of each pause and play in the server's log.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing changed.

## Verification
- The update from 26.16.0 straight to 26.18.0, with the code of both and invented data (2 people, 3,000 listens, likes, tags): history, likes and tags are the same, and the
  data is backed up first. Then back to 26.16.0: nothing is lost there, also of what 26.18.0 wrote. Then forward again: all there and in order, with what 26.16.0 wrote.
- All tests. The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.18.0.md`, `.claude-plugin/plugin.json`
