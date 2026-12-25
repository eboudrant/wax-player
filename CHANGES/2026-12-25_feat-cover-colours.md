# The player takes a hint of the cover's colour

## Intent
What plays should look a little like its cover, whatever the theme, and stay easy to read.
**Prompts summary:** slight colours from the cover for the player and maybe the details, first as proposals; the owner chose the background of the player and
of Now Playing, and the text of the album's details (the square turned over); then said yes to its pictures.

## Design
- **One colour for a cover**, found by the server once, the first time the album plays or is opened: the hue that most of the coloured part has, on 32 x 32 pixels from ffmpeg.
  Kept in library.db by the picture's hash; a black and white or nearly black cover has none. Nothing waits for it: it is in one of the next answers.
- **What a client makes of it** is a few sums on the theme's own colours (OKLCH: the theme's lightness, the cover's hue), the same for every client: `shared/cases/cover-colors.json`.
  Text keeps at least 4.5:1 against what is behind it, checked on every theme.
- The buttons, the progress, the volume, the meters and the heart keep the theme's colours. The tint takes the place of the blurred cover; a radio, whose picture has no colour from us, keeps it.
- **Off, Slight or More** for each profile, Slight at first. Off is as it was.
- While a colour is not known (not found yet, a radio, another server of an older version) the API says null and the blurred cover stays, as before.
- The colour moves in 0.9 s when the album changes, at once with reduced motion.
- The API only gets additions: `cover_color` with an album and with what plays, `cover_colors` in the status and in `POST /api/settings/theme`.

## Changes
- Server: `covercolors.py` (new), `appearance.py`, `database.py`, `handler.py`, `player.py`, `profiles.py`, `otherserver.py`.
- Page: `cover-colors.js` (new), the setting in Settings > Appearance, `styles.css`.
- Demo: the same setting, and the colours of some covers.

## Verification
- `test_covercolors.py`: one colour, none, many hues, a real picture, found once, one after the other, tried again later when it cannot be read; `test_appearance.py`: the choice, each profile's own.
- `shared.test.js`: 4.5:1 or more for every text, on five themes, two parts, four covers.
- `views.spec.js`: the details in colour (picture), the theme's own again for a black and white cover, the choice kept.
- The real server on a small invented library: a blue, a grey and an orange cover.

## Files modified
- `server/covercolors.py`, `server/appearance.py`, `server/database.py`, `server/handler.py`, `server/player.py`, `server/profiles.py`, `server/otherserver.py`
- `static/js/cover-colors.js`, `static/js/init.js`, `static/js/player.js`, `static/js/settings.js`, `static/index.html`, `static/styles.css`
- `demo/demo-data.js`, `demo/fake-api.js`, `demo/fake-data.js`, `shared/`, `tools/shared_files.js`
- `tests/test_covercolors.py`, `tests/test_appearance.py`, `tests/shared.test.js`, `tests/screenshots/`, `docs/design-system.md`, `CLAUDE.md`
