# One-row player bar on wide screens

## Intent
The owner asked for everything on one row in the mini player when the width allows it.
Prompt summary: "I like everything on one row in the mini player if the width allow it".

## Design
- From the `lg` breakpoint (1024 px), the bar is one row: cover, like, title, the waveform (or the plain seek line)
  taking the free width, then the controls and the volume. The title gets a fixed 15rem so the waveform has room.
- Below `lg` nothing changes: the seek bar is the first line of the bar, edge to edge (flex wrap, `order: -1`).
- The times under the artist are hidden in the one-row layout when the waveform shows them at its ends.
- The seek bar moved inside the row in the markup; the extra spacing for the taller bar only applies below `lg`.

## Changes
- `static/index.html`: seek bar inside the row, row wraps below `lg`.
- `static/styles.css`: breakpoint rules for the seek bar, spacing rules scoped below `lg`.
- `tests/screenshots/views.spec.js`: baseline for the plain seek line fallback.

## Verification
- Screenshot baselines regenerated: desktop (1280 px) shows one row, mobile is unchanged in layout.
- Checked in the browser at 1280 px and at tablet width (768 px) with the plain line, and at phone width.

## Files modified
- `static/index.html`, `static/styles.css`, `tests/screenshots/views.spec.js`, `tests/screenshots/{mobile,desktop}/*.png`
- `CHANGES/2026-12-04_feat-one-row-player.md`
