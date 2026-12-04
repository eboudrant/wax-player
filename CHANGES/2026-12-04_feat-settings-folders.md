# feat: settings page to choose the music folders, several allowed

**Date:** 2026-12-04
**Type:** Feature

## Intent

Configure the folder(s) to scan from the web UI instead of the MUSIC_DIR environment variable, with several folders.

### Prompts summary

1. Asked for a settings page to configure the folder(s) to scan.

## Design

- Folders are kept in `data/settings.json` (MUSIC_DIR stays the default). The primary folder keeps plain relative
  paths, so existing tags, likes, plays and album info stay attached; extra folders get a short name and an
  `@name/` prefix in stored paths, so folders never collide.
- A folder that is not available (unmounted share) keeps its tracks; a removed folder's tracks leave at the next scan,
  but user data keyed by path comes back if the folder is added again. Overlapping or duplicate folders are refused.
- Settings page (new nav entry, replaces the Rescan link): folders with track counts and availability, Remove, Add with
  a server-side folder browser, Rescan now with the last scan summary. In Docker, folders must be mounted first.

## Verification

- `python -m unittest discover -s tests`: 46 tests pass (new `tests/test_libraries.py`); ruff, bandit, node clean.
- Not yet checked in the browser on the live server.

## Files modified

| File | Change |
|------|--------|
| `server/libraries.py` (new), `server/scanner.py`, `server/handler.py`, `server/database.py` | Folders, scanning, API |
| `static/js/settings.js` (new), `static/index.html`, `static/js/router.js` | Settings page |
| `tests/test_libraries.py` (new) | Folder tests |
