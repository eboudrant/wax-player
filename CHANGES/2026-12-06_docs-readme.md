# docs: README rewritten for sharing, with screenshots

**Date:** 2026-12-06
**Type:** Docs

## Intent

The README was written for the owner's own setup (a private image, the Phase 0 spike first). Rewrite it for someone
discovering the project, with screenshots, like More'Wax's README.

### Prompts summary

1. Asked to redo the GitHub README and add a few screenshots, as for More'Wax, so the app can be shared.

## Design

- Same structure as More'Wax's README: a short pitch, screenshots, quick start with options (command line, Docker,
  Docker Compose), configuration table, architecture diagram (Mermaid), data storage, development, license.
- Screenshots come from the screenshot test baselines, which only show invented albums and covers (fake data, as the
  public repo requires): the desktop album page as the main image, then four phone screens (library, album, Up next,
  setup wizard), 200 px wide as in More'Wax. A caption says the covers are invented.
- The quick start follows the new shipping story: `python3 server.py` with the setup wizard and its command line
  options; `docker run --network host` with `eboudrant/wax-player:latest`; the Synology compose file. It explains why
  host networking is needed and that Docker Desktop on macOS and Windows should use the command line instead.
- A note that wax-player has no login, so it stays on the home network or behind an authenticating proxy.
- The Phase 0 tools move to a short section at the end.

## Changes

### `README.md`
- Rewritten.

### `docs/screenshot-*.png` (new)
- Copies of `tests/screenshots/desktop/album-about.png` and `tests/screenshots/mobile/{library,album,queue,setup-folder}.png`.

## Verification

- Every command, option, variable and path checked against the code (`server.py --help`, `server/config.py`,
  `docker-compose.synology.yml`, the workflows).
- No em dashes; no personal details (the screenshots show fake data only).

## Files modified

- `README.md`
- `docs/screenshot-desktop.png`
- `docs/screenshot-library.png`
- `docs/screenshot-album.png`
- `docs/screenshot-queue.png`
- `docs/screenshot-setup-folder.png`
- `CHANGES/2026-12-06_docs-readme.md`
