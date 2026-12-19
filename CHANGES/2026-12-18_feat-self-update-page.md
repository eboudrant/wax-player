# feat: wax-player updates itself from the page, and goes back

## Intent
Pull request 2 of `docs/self-update.md`: the Update button uses the launcher of pull request 1, so the DSM task and its script can go.

Prompts summary:
- "is there not an easier way than running a script every 5min? seems hacky", "roon was different and auto update"
- The plan: "OK, build it"; pull request 1: "Yes, merge it"

## Design
`docs/self-update.md`. What was settled while building:
- **`server/updates.py` asks the launcher through its pipe** and reads the answers in `state.json`. `data/update/` and `/cancel` are gone.
- **Does a release need a new image?** Known before the button is pressed: after finding a newer release, the daily check reads the `runtime`
  number in its `release.json`, once per release. No such file (a release from before 0.10.0): the image way too. The launcher decides again
  from the signed copy.
- **Two numbers are shown**: the version that runs, and the Docker image's, which is the one in the project's file. The steps in Container
  Manager name that one.
- **Go back** to the version before, confirmed like an update. Not during the two minutes a new version is on trial.
- **No notice for a version that failed here or that was left.** Settings still offers it ("Try again").
- **The image's age** is the date its Debian packages were installed (`/etc/wax-image-built`), not the build's: a cached layer stays old.
- **The volume is in the guide's file**, by name; an existing project works without it.

## Changes
- `server/updates.py`, `server/launch.py`, `server/handler.py`: `GET /api/update`, `POST /api/update`, `/api/update/back` (LAN only).
  `server/backup.py`: remembers when a newer version used the data last.
- `launcher/launcher.py`: tells the server its `runtime`. `Dockerfile`: the packages' date.
- `static/js/updates.js`, `settings.js`, `index.html`: the steps of an update, Go back, the image's row, a new image's steps, the old task's note.
- `tools/wax-update.sh` and `tests/test_wax_update_script.py` removed; `release.yml` attaches only the signed files.
- `docs/install-synology.md` (and so `/install/`), `docs/nas-deployment.md`, `docs/app-update.md`, `docs/self-update.md`, both `SKILL.md`, `README.md`,
  `docker-compose.synology.yml`, `CLAUDE.md`. `demo/fake-api.js`: the new fields.

## Verification
- `tests/test_updates.py` (19): the request needs the launcher, the latest newer release or the version before, its number typed back, the
  local network; a release for a newer image; answers read with care.
- `tests/docker-update-smoke.sh` goes through the page's API in the real image: update, failure, back, forward again.
- Screenshot tests: the update followed to the new version, going back, a failure, a new image with an old one and the old task.
- All unit tests, `node --test`, ruff, bandit, both smoke tests.
- Not tried: a real release (it needs the signing key), and Container Manager with the new volume.

## Files modified
- `server/updates.py`, `server/launch.py`, `server/handler.py`, `server/backup.py`, `launcher/launcher.py`, `launcher/runtime.json`, `Dockerfile`
- `static/js/updates.js`, `static/js/settings.js`, `static/index.html`, `demo/fake-api.js`
- `docs/install-synology.md`, `docs/nas-deployment.md`, `docs/app-update.md`, `docs/self-update.md`, `README.md`, `CLAUDE.md`
- `skills/install-on-synology/SKILL.md`, `skills/install-wax-player/SKILL.md`, `docker-compose.synology.yml`, `.github/workflows/release.yml`
- `tests/test_updates.py`, `tests/docker-update-smoke.sh`, `tests/install-page.test.js`, `tests/screenshots/`
- removed: `tools/wax-update.sh`, `tests/test_wax_update_script.py`
