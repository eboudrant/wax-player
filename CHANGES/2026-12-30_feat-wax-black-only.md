# The theme Wax is black

## Intent
Wax is black for everybody for now, whatever the light or dark setting of the device is. Prompts summary: "I only want it black for the moment, if user want light theme
they can use the hifi one."

## Design
- The black face stays as it was. The white one is gone, not switched off: it is all this pull request does, so reverting its merge brings the white face back with its tests and pictures.
- Who wants a light page takes Silver hifi in Settings > Appearance.
- The page for signing in keeps its own light and dark look.

## Changes
- `themes/wax.css`, `styles.css` and `theme.js` no longer look at the device's setting. The greys, red, green and amber that only the white page used are gone.
- `shared/themes.json`: Wax has no `light_face` any more. Its colours are the same as before.
- The demo is black, and so are the README's pictures.

## Verification
- A page test sets the device to light and to dark: page, player, the browser's bar and its own lists stay black.
- `tests/shared.test.js`: every letter of Wax is easy to read on every surface.

## Files modified
- `static/wax-design/`, `static/styles.css`, `shared/`, `tools/shared_files.js`, `tools/readme_pictures.js`, `docs/`, `CLAUDE.md`, `tests/`
