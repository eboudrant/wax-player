# feat: show the full folder path on every album

**Date:** 2026-12-04
**Type:** Feature (and a deep link fix)

## Intent

See where each album lives on the share. The folder was only a small, dim, truncated line at the bottom of the album
page, easy to miss, and relative to the music root.

### Prompts summary

1. Asked to see the path to the folder on every album.

## Design

- The album page shows the full path right under the artist, in a readable monospace line that wraps, can be selected,
  and has a copy button (clipboard API, or text selection where the browser blocks it on plain HTTP over the LAN).
- In Docker the share is mounted at `/music`, which is not the path the owner knows. `MUSIC_DIR_DISPLAY` sets the
  displayed root (`/volume1/music` in the NAS compose file); it defaults to `MUSIC_DIR`. For disc subfolders the path is
  the album folder, not `CD1`.
- The album list includes the folder: cards show it as a tooltip, and the library filter matches folder names.
- Fix: an `#album/<id>` link opened the library instead of the album, because startup rewrote the hash to `#library`
  before the albums were loaded. The starting hash is now kept and routed after loading.

## Changes

### `server/config.py`, `server/database.py`
- `MUSIC_DIR_DISPLAY`; `display_path()`; `folder` in the album list, `path` in the album detail.

### `static/js/album.js`, `static/js/library.js`, `static/index.html`
- Path block with copy button; folder tooltip on cards; filter on folders.

### `static/js/init.js`, `static/js/router.js`
- Keep the starting `#album/<id>` hash until the library is loaded.

### `docker-compose.synology.yml`, `README.md`
- `MUSIC_DIR_DISPLAY=/volume1/music`; documented.

### `tests/test_library.py`
- Album detail path (including disc folders), the host path mapping, folder in the list.

## Verification

- `python -m unittest discover -s tests`: 22 tests pass; ruff, bandit, `node --check` clean.
- Checked in the browser on a throwaway instance (port 8790, copy of the library) so the running server, which was
  playing on the Evo, was not restarted: the path shows under the artist with the copy button, and `#album/565` opens
  the album directly.

## Files modified

| File | Change |
|------|--------|
| `server/config.py`, `server/database.py` | Display root, path in the API |
| `static/js/album.js`, `static/js/library.js`, `static/index.html` | Path on the album page, tooltip, filter |
| `static/js/init.js`, `static/js/router.js` | Deep link fix |
| `docker-compose.synology.yml`, `README.md` | `MUSIC_DIR_DISPLAY` |
| `tests/test_library.py` | Path tests |
