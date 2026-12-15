# fix: the mini player's title on phones has room; no focus ring on Play after a click

## Intent
On a phone the player bar at the bottom showed only "Th..." of the title: its buttons took the whole row.

Prompts summary:
- Seen in the Blue glow screenshots (it was there in every theme); the owner: "Yes, fix it".

## Design
On a 390px phone the row had the cover (48px), the heart, five 40px buttons (Previous, Play, Next, Now Playing,
Up next) and the gaps, which left about 14px for the title. Below 640px (`sm`) the bar now keeps Play, Next and Up
next, as phone players do: Previous and the expand button are hidden. The cover and the title open the Now Playing
screen as before, and Previous is there with the big buttons. The title gets about 110px more ("The Long Way R..."
and the artist line instead of "Th..."). From 640px nothing changes.

The test helper that opens the Now Playing screen now clicks the title (the expand button is not on phones). That
showed an older issue: opened by a click on the title or the cover (not buttons), the screen put a focus ring on Play.
`nowplaying.js` now focuses Play with `focusVisible` set from the last input: a ring after a key, none after a click
or a tap.

## Changes
- `static/index.html`: `#np-prev` and `#np-expand` hidden below `sm`.
- `static/js/nowplaying.js`: the last input (keys or a pointer) decides the focus ring on Play.
- `tests/screenshots/views.spec.js`: a phone test (title wider than 100px, Previous and expand hidden, the cover opens
  the Now Playing screen); `openScreen` clicks the title.
- `tests/screenshots/mobile/*.png`: the player bar on every page.

## Verification
- Screenshot Tests in Docker: full suite green (200 passed). The desktop pictures did not change; the mobile ones only
  in the player bar.
- `python -m unittest discover -s tests`, `ruff check .`, `node --check`.

## Files modified
- `static/index.html`
- `static/js/nowplaying.js`
- `tests/screenshots/views.spec.js`
- `tests/screenshots/mobile/*.png` (40 pictures)
- `CHANGES/2026-12-15_fix-mini-player-title.md`
