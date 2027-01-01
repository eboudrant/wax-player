# The disc number of old MP3s

## Intent
Prompts summary: MP3s with the oldest tags (ID3v2.2) that say which disc they are from were read as if they said nothing, so an album of several
discs could fall into one.

## Design
- ffprobe has a word of its own for each of these tags but the disc: it gives that as `TPA`. It is looked for after the usual names.
- A file that was scanned before gets its disc number when it is read again, that is once it changes.

## Changes
- `tags.parse_probe`.

## Verification
- A test with a real MP3 that has such a tag: disc 0 before, 2 now.

## Files modified
`server/tags.py`, `tests/test_tags.py`
