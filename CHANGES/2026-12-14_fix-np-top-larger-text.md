# fix: Now Playing top bar at Larger text: the device name is cut, the buttons stay clear

## Intent
At Text size Larger on a phone, the device pill in the Now Playing top bar spread over the buttons on each side.

Prompts summary:
- Seen in the screenshots of the typography PR; the owner: "Yes, fix it".

## Design
The top bar is a grid: the buttons on each side, the device pill centred in the middle column. The pill is centred,
not stretched, so its width is its content's (its smallest size is the whole name, whatever `truncate` says) and only
`max-width: 50cqw` held it. On a phone at Larger the middle column is narrower than that, so the pill spilled over.
It now also stops at its column (`max-width: min(50cqw, 100%)`): the name is cut with an ellipsis.
The pill was in fact a little past its column at the default size too (it only touched the buttons' empty boxes), so
the cap alone would have cut a name that fits today. On phones (the screen under 480px wide) the bar gives the name
more room: 4px between its parts instead of 12px, 8px at the edges instead of 16px (the 48px icon boxes already leave a
margin around each icon), 12px inside the pill instead of 16px. "Living room" fits whole again at the default size, and
at Larger it is cut, clear of the buttons.

## Changes
- `static/styles.css`: `.npf-top > .npf-device` max-width; tighter top bar under 480px.
- `tests/screenshots/views.spec.js`: the text size test checks that the pill stays between the buttons.
- `tests/screenshots/mobile/now-playing.png`, `now-playing-details.png`, `now-playing-meters.png`,
  `text-larger-now-playing.png`: updated (the top bar only).

## Verification
- Screenshot Tests in Docker: full suite green; only the four mobile Now Playing pictures changed, in the top bar.
- `python -m unittest discover -s tests`, `ruff check .`.

## Files modified
- `static/styles.css`
- `tests/screenshots/views.spec.js`
- `tests/screenshots/mobile/now-playing.png`
- `tests/screenshots/mobile/now-playing-details.png`
- `tests/screenshots/mobile/now-playing-meters.png`
- `tests/screenshots/mobile/text-larger-now-playing.png`
- `CHANGES/2026-12-14_fix-np-top-larger-text.md`
