# Release 26.19.0

## Intent
A library that stays quick with a long history, a click on Play or Pause that is not lost, and Automatic, a new choice for the queue, reach the servers in use.
**Prompts summary:** yes to preparing the release, as a trial with nothing going out yet.

## Design
- 26.19.0: there is something new, so the second number goes up.
- Kind: normal is advised. Nothing has to be done by hand. The Base stays base-2026.1: the image's files are the same.
- Not in the notes, as nobody sees it: GitHub runs all of the page's quick tests.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing changed.

## Verification
- The update from 26.18.0, with the code of both and invented data (2 people, 3,000 listens, likes, tags): history, plays, statistics, likes and tags are the same, and the data is
  backed up first. Then back to 26.18.0: nothing is lost, also of what 26.19.0 wrote, and Automatic reads as "a queue per device" there. Then forward again: all there, and
  Automatic is still chosen.
- All tests. The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.19.0.md`, `.claude-plugin/plugin.json`
