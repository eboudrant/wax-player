# feat: command line options and a first-run setup wizard

**Date:** 2026-12-06
**Type:** Feature

## Intent

Make wax-player easy to share: someone else should be able to start it from the command line or Docker and set it up
from the browser, without editing environment variables.

### Prompts summary

1. Asked for a way to ship the app so it can be shared: run it on the command line, a wizard for the initial setup,
   and eventually a released Docker image.

## Design

- **Command line** (`python3 server.py --help`): `--music DIR`, `--data DIR`, `--port N`, `--offline`, `--version`.
  Options become the environment variables of the same settings before the server reads its configuration, so they win
  over `data/.env`. At startup the server checks that `ffprobe` and `ffmpeg` are installed (with install hints for
  macOS, Debian/Ubuntu and Windows), reports a busy port clearly, and prints the LAN address of the web UI.
- **Setup wizard**, as in More'Wax: shown over the page while the library is empty and setup was never finished
  (`setup_done` in `data/settings.json`). An existing library never sees it. Three steps:
  1. Music folder: a folder browser (the Settings one, `/api/fs`), "Use this folder", several folders allowed.
     The first folder of a new install replaces the default `MUSIC_DIR` when that folder does not exist and has no
     tracks; an unmounted NAS share that still has tracks stays the primary folder.
  2. Device: the UPnP / DLNA players found on the network, "Search again", or "Skip for now".
  3. Album info: look it up online (MusicBrainz, Wikipedia, Apple, Deezer) or stay offline. Saved as
     `metadata_online` in `data/settings.json`; `METADATA_ONLINE` in the environment still wins, and the wizard says so.
  Finishing starts the scan.
- The album info worker always runs and skips its passes while offline, so the wizard can turn it on without a restart.
- `RENDERER_FILTER` now defaults to empty (every UPnP / DLNA player): a shared app must not only list Cambridge
  devices. The owner's launch entry sets `RENDERER_FILTER=cambridge`, and the NAS compose file shows the line.

## Changes

### `server.py`
- argparse options, ffmpeg check, port error, LAN address in the banner.

### `server/setup.py` (new), `server/handler.py`
- `GET /api/setup`, `POST /api/setup/finish`; `apply_saved()` at startup.

### `server/libraries.py`
- The first folder replaces a missing default `MUSIC_DIR` without tracks.

### `server/metadata.py`
- The worker checks `METADATA_ONLINE` before each pass instead of not starting.

### `server/config.py`, `server/renderers.py`
- `RENDERER_FILTER` defaults to empty.

### `static/js/setup.js` (new), `static/index.html`, `static/js/init.js`
- The wizard, opened after the first load when the server says it is needed.

### Tests
- `tests/test_setup.py`: wizard needed only for a new install, first folder becomes primary, an unmounted share keeps
  its place, the saved online choice and the environment override, CLI options, `--version`.
- Screenshot tests: the three wizard steps (mobile and desktop) with fake folders and devices; the disabled Next button
  without a folder.

### `.claude/launch.json`, `docker-compose.synology.yml`, `README.md`, `CLAUDE.md`
- Device filter for the owner's setup, the new default documented.

## Verification

- Unit tests, ruff, bandit.
- A second server with an empty data folder (`--port 8790 --data <scratch>`): the wizard opened; a fake music folder was
  added (it became the primary folder), the device step listed the players on the network (none selected), "Stay
  offline" was chosen, and the library filled with the two fake albums. `settings.json` had `setup_done` and
  `metadata_online: false`; a reload did not show the wizard again.
- Screenshot baselines regenerated: only the six new wizard images were added, no existing image changed.

## Files modified

- `server.py`
- `server/setup.py`
- `server/handler.py`
- `server/libraries.py`
- `server/metadata.py`
- `server/config.py`
- `server/renderers.py`
- `static/js/setup.js`
- `static/index.html`
- `static/js/init.js`
- `tests/test_setup.py`
- `tests/screenshots/fixtures.js`
- `tests/screenshots/views.spec.js`
- `tests/screenshots/{mobile,desktop}/setup-{folder,device,online}.png`
- `.claude/launch.json`
- `docker-compose.synology.yml`
- `README.md`
- `CLAUDE.md`
- `CHANGES/2026-12-06_feat-setup-wizard.md`
