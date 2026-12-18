# feat: a notice when a new version is out, and an update from the page on a Synology

## Intent
The owner asked: "could we have auto update from the app when deployed on Synology? If not, could we have a popup saying new
version available (in both cases actually)". The last piece before release 0.9.4.

Prompts summary:
- A "new version available" notice on every install: the server asks GitHub for the latest release about once a day, no personal
  data; a card in the page, dismissed per version; Settings shows the running and the latest version; an off switch; offline mode
  respected.
- On a Synology, an Update button without giving the container the Docker socket: a request file in the data folder, picked up by
  a DSM Task Scheduler script that validates the version strictly, changes the pinned number, pulls, restarts, and goes back if the
  new version does not answer. Without the task, no button: the notice says how to update by hand.
- Plan first (`docs/app-update.md`), with a static mock as a PR artifact; the owner said "OK, build it".

## Design
The whole design, the alternatives weighed (Docker socket, Watchtower, Container Manager's notice, DSM's API, SSH, `latest` and a
nightly pull) and the security notes: `docs/app-update.md`. In short:
- **The check** (`server/updates.py`): `GET api.github.com/repos/eboudrant/wax-player/releases/latest` a minute after the start,
  then once a day (6 hours after a failure), `User-Agent: wax-player` and the last ETag, nothing else. Only `tag_name` is used, only
  as `vX.Y.Z`; the release page's address is made by the server. Kept in `data/update-check.json`. Never in offline mode
  (`METADATA_ONLINE`), never with the switch off (`settings.json` `update_check`); `UPDATE_CHECK=0` locks it off.
- **The card**: the app's notification card, with the app icon, stacked (the buttons on a line of their own, so the title is read
  whole). What's new, then Update (task there, local network) or How to update. Once a day per browser at most; its x, a swipe,
  Esc or Clear all close it for that version only (`Toasts.show({ onDismiss })`, told only when the owner closes it). Only for a
  released version: `main` and `dev` see the latest release in Settings, no card.
- **Settings > Updates**: an eighth category, in a new group "wax-player", in place of the version line under the list: running and
  latest version, Check now, "Tell me about new versions", the Update part (the button, the wait, or Container Manager's three
  steps), the last update with its log. Four "Find a setting" entries.
- **The update from the page**: `POST /api/update {version, confirm: version}`, refused through the tunnel, only the latest release
  found and newer than this one, only when the NAS's task was seen in the last 36 hours. It writes `data/update/request` with the
  number only. A request the task has not taken in 15 minutes is dropped, and the page says so.
- **The script** (`tools/wax-update.sh`, put once next to the project's file, run as root every 5 minutes by Task Scheduler): reads
  at most 32 bytes from inside `data/update/`, accepts only `X.Y.Z` newer than the project's pinned number, needs exactly one
  `image: eboudrant/wax-player:X.Y.Z` line, pulls first (a failed pull changes nothing), keeps the file as `.before-<version>`,
  changes that one line, `docker compose -p <the container's Compose project> up -d`, waits up to 10 minutes for `/api/status` to
  report the new version, else puts the old file back and restarts the old version. The data folder's path and the port come from
  `docker inspect`, the image name is written in the script. One run at a time (a lock in `/tmp`). Its log stays next to it.
- **What root writes**: never in a folder wax-player's user can write in. Its files (`agent.json` once a day, `status.json`,
  `result.json`) go in `data/update-nas/`, made and owned by root, written from inside it after checking where it is. The
  entrypoint can give all of `/data` to the app's user (when the owner changed): the script then makes that folder again.
- **Release order**: `release.yml` now creates the GitHub release after the image push (a server never hears of a version it
  cannot pull yet), with `wax-update.sh` attached.

## Changes
- `server/updates.py` (new): the check, its cache and switch, the request, the task's files, `public()`.
- `server/handler.py`, `server.py`: `GET /api/update`, `POST /api/update/settings`, `/check`, `/api/update`, `/cancel`; the check
  starts in the background.
- `static/js/updates.js` (new): the card, the result card, Settings > Updates, the confirmation, the wait and the reload.
- `static/js/toasts.js`, `helpers.js`: `onDismiss`, `stacked` and `Toasts.close(key)`.
- `static/index.html`, `settings.js`, `init.js`, `styles.css`: the Updates category and page, the confirmation window, the search
  entries; tokens only.
- `tools/wax-update.sh` (new): the script for the NAS.
- `.github/workflows/release.yml`: the GitHub release last, with the script attached. `tests/docker-smoke.sh`: `/api/update`
  answers offline.
- `demo/fake-api.js`: `/api/update` (the demo is no release: no card), updates refused. `tests/screenshots/fixtures.js`: the same,
  fake versions, up to date unless a test says otherwise.
- `docs/install-synology.md` ("Updating from wax-player's page"), `docs/nas-deployment.md`, both `skills/*/SKILL.md` (the skill
  may open Task Scheduler for this task only, with the user's yes), `README.md` (`UPDATE_CHECK`, "New versions and updates",
  Releases), `CLAUDE.md` (code map), `docs/app-update.md` (built).

## Verification
- `tests/test_updates.py` (14) against a pretend GitHub: versions compared as numbers, bad tags, nothing sent but the user agent,
  the link made here, once a day with the ETag, offline and the switch, failures, no card for `dev` or `main`; the request: needs
  the task, only the latest newer release confirmed with its number, LAN only, dropped when not taken, what the script wrote read
  with limits, links refused.
- `tests/test_wax_update_script.py` (12) runs the script with a pretend `docker` and `curl`: an update on the one line, pulled
  before anything stops; a failed pull; going back; neither answering; refused requests (`0.9.5; touch`, `$(...)`, `latest`, older,
  same, 5000 bytes, a link, a folder) never echoed; a project on `latest`, `main` or another image; a link put in place of its
  folder; the lock; `compose.yaml` from DSM's editor.
- Tried by hand on a test server (another port, its own data): the card from the real GitHub answer, Settings > Updates, the
  confirmation, the request, then the real script (pretend `docker` whose pull fails) taking that request: the page showed the
  result by itself. Phone size checked.
- `ruff format`, `ruff check`, 458 unit tests, bandit, `node --check`, node tests, screenshot tests updated (new: the card, Settings >
  Updates with the button and by hand, the confirmation).
- Not tried: a real Synology (Task Scheduler's labels, Container Manager's page after the file changed from outside).

## Files modified
- `server/updates.py` (new), `server/handler.py`, `server.py`
- `static/js/updates.js` (new), `static/js/toasts.js`, `static/js/helpers.js`, `static/js/settings.js`, `static/js/init.js`,
  `static/index.html`, `static/styles.css`
- `tools/wax-update.sh` (new)
- `.github/workflows/release.yml`, `tests/docker-smoke.sh`
- `demo/fake-api.js`, `tests/demo.test.js`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js` and its PNGs
- `tests/test_updates.py` (new), `tests/test_wax_update_script.py` (new)
- `docs/app-update.md`, `docs/install-synology.md`, `docs/nas-deployment.md`, `skills/install-on-synology/SKILL.md`,
  `skills/install-wax-player/SKILL.md`, `README.md`, `CLAUDE.md`
- `CHANGES/2026-12-18_feat-app-update.md`
