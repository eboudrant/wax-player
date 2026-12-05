# Library and Stats use the full window width

## Intent
The owner asked: "in the ui uses as much as possible of space on the width, with some good padding on each side".

## Design
- The Library and Stats pages no longer stop at 1280 px (`max-w-7xl`): they span the window, with side padding that
  grows with the screen (24 px on phones, 40 px from 768 px, 56 px from 1280 px). The header uses the same padding,
  so the logo and the device button line up with the content.
- From 1024 px the cover grid fills the row with as many columns as fit at 190 px or more (8 on a 1920 px window),
  and the wall view with tiles of 110 px or more (16 at 1920 px), instead of fixed 5 and 10 columns that only made
  the covers bigger.
- Settings keeps its narrow column (`max-w-3xl`): it is a form, long lines would not help.

## Changes
- `static/index.html`: header and page padding, no width cap on Library and Stats, auto-fill cover grid.
- `static/js/library.js`: the same auto-fill columns for the grid and the wall view.

## Verification
- In the browser at 1920 px: Library grid 8 columns, wall view 16, Stats spans the width, header aligned.
- Screenshot tests: desktop baselines updated (wider padding at 1280 px); mobile ones unchanged.

## Files modified
- `static/index.html`, `static/js/library.js`, desktop screenshot baselines
