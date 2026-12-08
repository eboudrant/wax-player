# fix: the discs of one set are not duplicate albums

**Date:** 2026-12-08
**Type:** Fix

## Intent

"Mo' Wax Compilation: Royalties Overdue" (CD1/ and CD2/, 8 different tracks each, album tags differing by a colon)
was listed as an error. The owner: "it shouldn't be an error since file content is different and it's not the same
folder, we have CD1 and CD2".

### Prompts summary

1. "This one is not clear, what is going on?" (a 2-CD set shown as two albums: CD1 tagged "...: Royalties Overdue",
   CD2 "...- Royalties Overdue").
2. "It shouldn't be an error since file content is different and it's not the same folder, we have CD1 and CD2."

## Design

- An error whose albums are the discs of one set (own subfolders, or own disc tags or disc numbers, and other tracks)
  is no longer listed. Errors are now only two copies of the same tracks, or one album whose tags disagree.
- Whether such discs show as one album is the album grouping's business (a separate change), not the duplicate check's.

## Changes

- `server/duplicates.py`: `find` leaves out kind "discs".
- `static/js/settings.js`: the "discs" text and advice removed.
- README, CLAUDE.md.

## Verification

- `tests/test_duplicates.py`: a CD1/CD2 set with different album titles is not listed (and is still classified as discs).
- The owner's library, read only: 1 error (Viva Tu, a split album), 79 warnings; Mo' Wax no longer listed.
- `ruff`, `bandit`, the full unittest suite (223), demo tests, screenshot tests.

## Files modified

- `server/duplicates.py`, `static/js/settings.js`, `tests/test_duplicates.py`, `README.md`, `CLAUDE.md`
