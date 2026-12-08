# feat: explain each duplicate; an album whose tags disagree is retagged, never moved

**Date:** 2026-12-08
**Type:** Feature

## Intent

An error (two albums of the same title in one folder) said "its tags disagree, or it holds two copies", without saying
which. In the owner's library neither error was a duplicate: "Viva Tu" is one 13-track album whose tracks 04 and 06
carry another album and artist tag, and "Mo' Wax Royalties Overdue" is a 2-CD set whose disc titles differ by a colon.
Fix… on them would have moved real tracks to the trash. Each entry now says what it is and what differs, and only real
copies can be fixed.

### Prompts summary

1. "For the case with error would be nice to have an explanation of the discrepancy, especially with errors." The
   owner's two errors were looked at (neither a duplicate) and a plan shown: "Yes, build it".

## Design

- **What an error is** (`duplicates.explain`, from the tracks' tags):
  - **copies**: at least half of the smaller album's track titles are in the other (file sizes alone are not used:
    different tracks can have the same size);
  - **discs**: the albums are in different subfolders, or have different disc tags or disc numbers;
  - **split**: otherwise, one album whose tags disagree.
- **What differs**: album, album artist, artist and year, when each album has one value and they differ (a field that
  varies inside an album, like a compilation's artists, is not the discrepancy); per album its track count, track
  numbers (as ranges: 1-3, 5, 7-13), subfolder and first file names.
- **Advice**: copies: fix one of the two. Discs: give every disc the same album title. Split: give every track the
  tags of the most tracks (an empty value only when there is no other), naming the files that differ now.
- **Only copies can be fixed**: no Fix… for discs or a split album, and the server refuses them too (409).
- **Warnings** say how the copies differ: format, track count or length, year, a name written differently, or the
  same files.

## Changes

- `server/duplicates.py`: `explain`, `_ranges`, `_summary`; error groups carry `kind`, `differences`, `tracks`.
- `server/trash.py`: `_group_of` refuses an error that is not copies.
- `static/js/settings.js`: `_errorExplainHtml`, `_warningExplainHtml`; Fix… only where fixable.
- Demo: the invented error is a split album with its differences; refused if fixed.
- README, CLAUDE.md.

## Verification

- `tests/test_duplicates.py`: split album, discs of one set (with file sizes equal by chance), two copies, ranges.
  `tests/test_trash.py`: a split album is never moved. `tests/demo.test.js`.
- Screenshot `duplicates.png` (desktop, mobile) with the explained error; the suite twice without retries.
- End to end on a generated sample library (split album, 2-CD set with different disc titles, two copies in one folder,
  a warning): each classified and explained; Fix… only on the copies; the server refused the other two; fixing the
  copies moved only that album's 2 files. Found and fixed on the way: generated discs with equal file sizes were taken
  for copies (now titles only).
- The owner's library, read only: Mo' Wax is "discs", Viva Tu is "split", neither offers Fix….
- `ruff format`, `ruff check`, `bandit`, the full unittest suite (223).

## Files modified

- `server/duplicates.py`, `server/trash.py`
- `static/js/settings.js`
- `demo/fake-api.js`, `tests/demo.test.js`, `tests/test_duplicates.py`, `tests/test_trash.py`
- `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/duplicates.png`
- `README.md`, `CLAUDE.md`
