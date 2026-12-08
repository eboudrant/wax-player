# fix: review before 0.7.0: Synology thumbnail folders do not keep a removed copy's folder

**Date:** 2026-12-08
**Type:** Fix

## Intent

The review before releasing 0.7.0 (removing duplicate copies). On a Synology NAS, DSM writes thumbnails into an
`@eaDir` folder inside music folders, one subfolder per file (`@eaDir/01.flac/SYNOPHOTO_THUMB_M.jpg`). Those nested
files were not seen as sidecars, so a removed copy's folder almost never moved as a whole: its tracks went to the
trash and its cover, log and thumbnails stayed behind. Safe, but not the intended cleanup.

### Prompts summary

1. "Then test it with a sample data set and if ok release it." The review before the release found this case.

## Design

- A file under any of the system folders the scan already skips (`config.SKIP_DIRS`: `@eaDir`, `#recycle`, ...) at any
  depth counts as a sidecar, like cover images and rip files. Any other music file still keeps the folder.
- Plugin version 0.7.0 for the release.

## Changes

- `server/trash.py`: `_only_album_files`.
- `.claude-plugin/plugin.json`: 0.7.0.

## Verification

- `tests/test_trash.py`: the whole-folder test has an `@eaDir/01.mp3/` thumbnail and moves it with the folder.
- `ruff format`, `ruff check`, the full unittest suite.

## Files modified

- `server/trash.py`, `tests/test_trash.py`, `.claude-plugin/plugin.json`
