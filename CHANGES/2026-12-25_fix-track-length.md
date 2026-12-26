# The length of a track is easier to read

## Intent
The length at the end of a track on the album's page was small and faint.
**Prompts summary:** the owner found the length not visible enough and chose the larger of two drawings: one size more, in the softer text colour.

## Design
- `text-sm` in `on-surface-v`, where it was `text-xs` in `outline`: as large as the title and softer, so the title still comes first.
- Only the album's tracks. The track number, the plays, the heart and the buttons stay as they are, and so do the other lists.
- The length takes a little more room, so a long title goes to its second line a little sooner.

## Changes
- `static/js/album.js`: the classes of the length. `static/lab/`: the same in the track rows.

## Verification
- The page tests, their pictures made again and looked at.

## Files modified
- `static/js/album.js`, `static/lab/components.html`, `static/lab/themes.html`
- `tests/screenshots/`: the pictures with an album's tracks
