# fix: a new album shows although its cover fails

## Intent
Prompts summary: look over the server for faults like the one that hid new music.

## Design
The check for new music tells open pages of a new album once its cover is made. When that failed (a full disk, say), the album was in the library, but no page heard of it: the next check found nothing new, and the album showed only
after the next full scan, up to an hour later. Now it is told in that case too. The cover is tried again, as before.

## Changes
- `server/scanner.py`: `scan`; what the counter of regroupings begins with, in its comment

## Verification
- `tests/test_new_music.py`: a new album whose cover fails is told of. It fails without the change.

## Files modified
- the files above
