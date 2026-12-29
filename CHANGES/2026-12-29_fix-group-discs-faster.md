# fix: grouping discs is done at once

## Intent
Prompts summary: grouping the discs of a large album could take a while and nothing showed that it worked. It should be fast, and the page should say that it is at work.

## Design
Each change of a set worked out all albums of the library again, twice when the genres were sent along, and every other request waited meanwhile. Only the albums of that set can change, as no file was read since, so only they are worked out now, with what lies beside them in their folders, which decides how they are grouped. The same for a correction of one album.

- The result has to be the one of the whole library. When the tracks turn out to be grouped in another way than before (a scan that found music and did not group it yet), the whole library is worked out as before.
- A set is never worked out from a part of it: all its discs come along, also those of another set that names the same album. After an update or a backup brought back, and before the next scan, the whole library is worked out as before.
- With an invented library of 1,300 albums (16,900 tracks) and a set of 18 discs: 0.03 s instead of 0.8 s; on the same computer slowed down, 0.06 s.
- There is nothing left to count, so there is no progress bar. The button says "Grouping…", "Saving…" or "Ungrouping…" as soon as it is pressed, and neither button takes a second press until the answer is there.
- Closing the step or the page stops nothing: the server finishes what it was asked. When no answer comes, the step says that it may be done all the same, and the library is read again.

Nothing changes in the API or in what is stored.

## Changes
- `server/scanner.py`: `rebuild_albums(only=…)`, `_around`; `albumsets.whole_sets`; `_lay_sets` and `_set_folder` get the folders of the other albums
- `server/albumsets.py`: `_regroup` says which discs, `discs_in`; the genres are not saved a second time when they are the same, written otherwise
- `server/albumedits.py`: a correction works out its own album
- `static/js/albumsets.js`: `working`, a lost answer

## Verification
- `tests/test_albumsets.py`: random libraries, grouped, changed, taken apart, brought back and corrected; after each step the whole library is worked out as well and must say the same, row by row; two sets that name the same album, a correction that a new set overtook, a backup brought back
- Page test: the button at work, no second press, no answer

## Files modified
- the files above, `tests/screenshots/views.spec.js`
