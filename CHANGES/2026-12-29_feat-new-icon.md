# feat: a new icon

## Intent
Prompts summary: a record with the letters "Wax" cut out takes the place of the round label, in the browser's tab, on the Home Screen, in the demo and on the project's page. The drawing may change again, so the next one should be one file and one command.

## Design
- **One drawing**, `tools/icon/icon.svg`; `python3 tools/icon_files.py` makes every file from it. `made.json` says of which drawing the pictures are, and a test compares.
- **In the tab** the record lies on a white disc a little larger: the letters are cut out and need white behind them, and on a dark tab the thin rim keeps the record visible, at 16 pixels too.
- **On the Home Screen** it lies on a white square. A phone that cuts icons to a circle gets a picture of its own (`icon-maskable-512.png`), where the record is inside the safe circle. The dark ground while it opens stays.
- **The players' test** shows the icon and asks whether the device shows it. Devices keep a picture by its address, so there the address changes with the icon.
- The pictures have no transparency and nothing written into them besides the picture.

**What a user sees:** the tab has the new icon after the update; a browser may show the old one for some days, as it keeps these for long. An icon that is already on a Home Screen often stays the old one until it is removed and added again.

## Changes
- `tools/icon/`, `tools/icon_files.py`; `static/logo.svg`, `static/icon.svg`, `static/icons/`, `static/manifest.webmanifest`
- `server/devicetest.py`: the picture's address
- `README.md`: the icon at the top; `docs/synology-package.md`: where icons come from
- `tests/screenshots/`: the players' test with the new icon

## Verification
- `tests/test_icon.py`: every file is of this drawing, no notes, no transparency, the safe circle, a drawing keeps the colours its own `<svg>` says, the test's address
- Looked at in 16 and 32 pixels on light and dark tabs, on screens with one and two pixels for each point

## Files modified
- the files above, `CLAUDE.md`
