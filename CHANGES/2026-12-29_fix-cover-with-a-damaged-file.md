# fix: a found cover stays when the album's own picture cannot be read

## Intent
Prompts summary: a scan of a real library dropped one cover that had been found online, each time.

## Design
An album without a picture gets a cover found online. When its folder has a picture, that one wins, so a scan dropped the found cover first and then made the folder's. A damaged `cover.jpg` gives no picture: the album was left without a cover until the next search found the same one again, at every scan. Now the folder's picture is made first, and the found cover goes only when that worked. The folder's picture is tried at each scan as long as the album has a found cover: a file that could not be read just once, or a cover found while the picture came in, is put right by the next scan. A cover chosen by hand stays, as before.

## Changes
- `server/scanner.py`: `refresh_art`

## Verification
- `tests/test_covers.py`: a damaged picture, three scans, then one that can be read (fails without the change); a cover found after the picture was read; a picture that could not be read once

## Files modified
- the files above
