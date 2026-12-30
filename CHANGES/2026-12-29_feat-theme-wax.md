# feat: the theme Wax, black and white

## Intent
Prompts summary: "Yes, build it", to a plan with pictures: a theme in the black and white of the icon, for new installations.

## Design
- **One theme, two faces.** A white page or a black page, after the device's own light or dark setting, at once when it changes. The player (the bar, Now Playing) is the record: black in both. Everything outside `@media` in `themes/wax.css` is the black face, what is inside is all that the white one changes.
- Greys without a tint. Colour only in covers, hearts, the red of the meters, faults, and the outcome colours of Stats, deeper on the white page. The device's name in the top bar is black or white, not green (`--wx-device-ink`).
- **Grooves:** thin rings around the cover in the player, not moving. The Now Playing screen says where its cover is (`--wp-cover-x`, `--wp-cover-y`), so they go around it in every layout. They stay when the cover's colour is on.
- The cover's colour in the player is off in this theme until a level is chosen; a level that was chosen stays. The other themes start with a hint of it, as before.
- **Who has the app keeps what they see.** Only a data folder with nothing in it begins with Wax, and that is written down at its first start. With data in it and no theme chosen, the theme shown until now is written down (Black hifi, or Blue glow from older meters). When nothing is written down, for whatever reason, it is Black hifi. A client that does not know the name shows its own default.
- `shared/themes.json` gets a `light_face` for a theme that has two; the theme itself is the black one. Nothing that was there changes.

**What a user sees:** a new installation is black and white, with the grooves of a record around what plays. Everybody else finds "Wax" in Settings > Appearance.

## Changes
- `static/wax-design/`: `themes/wax.css`, a ramp of greys in `tokens.css`, `theme.js` (the name; draws again when the device's setting changes)
- `static/styles.css`: the theme's touches; `static/js/nowplaying.js`: where the cover is; `static/js/settings.js`: the cover's colour follows the choice at once
- `server/appearance.py` (`at_start`, `NO_COVER_COLOR`), `server.py`: the first theme, before the databases are made
- `demo/fake-api.js`, `tools/shared_files.js`, `shared/`

## Verification
- Tests for the start: an empty data folder, each file that old data can consist of, a choice made before, another profile's, blue meters, a disk that takes nothing
- Every text of both faces has 4.5:1 or more on the page and its cards, tested, and in the player with a cover's colour too
- Page tests: the library, an album, Now Playing and the meters in white and in black, and the change while the page is open
- Looked at: menus, dialogs, Stats, Settings, the first start, larger text, phone, tablet and desktop

## Files modified
- `static/wax-design/`, `static/styles.css`, `static/index.html`, `static/lab/`, `static/js/`, `server/appearance.py`, `server.py`, `demo/fake-api.js`, `tools/shared_files.js`, `shared/`, `tests/`, `docs/design-system.md`, `CLAUDE.md`
