# feat: disc subfolders (CD1, CD 2, Disc 3) make one album when their titles agree

**Date:** 2026-12-08
**Type:** Feature

## Intent

Disc subfolders were joined into one album only when their album tags matched exactly once " - CD1" was removed.
In the owner's library 10 of the 49 folders with disc subfolders showed as several albums; 7 of them are one release
whose disc titles differ only by a disc marking or punctuation.

### Prompts summary

1. "Can we add a rule for multi disc when we have CDx folders?" and "it is the only folder with CD1 and CD2?" (no: 49
   folders, 10 split). The plan (merge when the titles agree, keep discs with titles of their own apart, a dry run on
   the library first) was approved: "Yes, build it".

## Design

- For a folder with disc subfolders (`CD1`, `CD 2`, `Disc 3`, `Disk4`, `CD5 Name`, as `album_folder` already knew),
  each disc's album title loses its disc marking: a prefix (`Disc 1 - X`, `CD 1 - X`), a suffix (`X - CD1`, `X (CD2)`,
  `X (1 of 2)`), or a plain number in brackets (`X (1)`, only inside disc folders). Then case and punctuation are
  ignored.
- When every disc that has a title gives the same title, the discs are one album, named after the first disc's title
  ("Mo' Wax Compilation: Royalties Overdue", not the CD2 spelling). A disc with no title ("Unknown Title", empty) joins.
- Discs with titles of their own stay separate albums: a box of 18 albums (Depeche Mode "MODE: Violator", "MODE: Ultra"),
  "Parallel" and "871", a mix and an interview.
- Grouping version 4: the next scan regroups the library once; the owner's data follows merged albums as with the
  other disc merges (`userdata.move_album_keys`). Tags are only read.

## Changes

- `server/scanner.py`: `disc_set_title`, `_disc_folder_titles`, `DISC_PREFIX`, `NUMBER_SUFFIX`; `rebuild_albums`
  uses them; `GROUPING_VERSION` 4.
- README, CLAUDE.md.

## Verification

- `tests/test_multidisc.py`: `disc_set_title` patterns; with real files scanned: a colon vs a hyphen, `Disc 1 - X`,
  `X (1)`, an untitled disc join; a box of albums and two titled discs stay apart; disc order kept.
- Dry run on a copy of the owner's library (regrouped with the new rule): 1,275 -> 1,268 albums; exactly the 7
  expected merges (Mo' Wax, Gregory Isaacs, Moby, 3 Aphex Twin, Modeselektor); nothing else changed; 144 plays kept,
  none on a missing album.
- `ruff`, `bandit`, the full unittest suite (227).

## Files modified

- `server/scanner.py`, `tests/test_multidisc.py`, `README.md`, `CLAUDE.md`
