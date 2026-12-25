# New versions: a notice, and an update from the page on a Synology

> **Built in 0.9.4.** Part A is how the notice works today (also when Settings opens, since app-2026.5); part B is retired.

> **Part B is retired.** Since 0.10.0 wax-player updates itself, without a task on the NAS: [self-update.md](../self-update.md). Part A, the
> check and the notice, is as described here. `tools/wax-update.sh` is still attached to the 0.9.4 and 0.9.5 releases.

Status: OK from the owner on 2026-12-18, built in the same pull request. Changes since the plan: the script writes in a folder of
its own (`data/update-nas/`, see Security), and the release workflow publishes the GitHub release after the image.

The owner asked: "could we have auto update from the app when deployed on Synology? If not, could we have a popup saying new
version available (in both cases actually)". Two parts:

- **A. A notice** on every install: "wax-player 0.9.5 is available", with a link to what is new. Settings shows the version that
  runs and the latest one.
- **B. An Update button** on a Synology, which needs a small task set up once in DSM. Without it, the notice says how to update
  by hand, as the guide does today.

## In short

- Once a day the server asks GitHub for the latest release (one request, no personal data, no library content). Off with a switch,
  and never in offline mode.
- A notification card says a new version is there. "Later" hides it until the next version.
- The container gets **no Docker socket**. The button only writes the wanted version number into the data folder. A script of ours,
  run every 5 minutes by DSM's Task Scheduler as root, reads that number, checks it strictly, changes the number in the project's
  file (the same line the guide changes by hand), pulls, restarts, and goes back to the old version by itself if the new one does
  not answer.
- Without that task, no button: the notice and Settings give the guide's three steps in Container Manager.

## A. "A new version is available"

### The check (`server/updates.py`)

- `GET https://api.github.com/repos/eboudrant/wax-player/releases/latest`, at start (after a minute) and then every 24 hours, with
  `User-Agent: wax-player` (no version, no address, nothing else) and `If-None-Match` with the last ETag, so most checks cost
  GitHub nothing. 10 s timeout. A failure is kept quiet (one line in the log) and tried again 6 hours later.
- The release workflow creates the GitHub release last, once its image is on Docker Hub, so a server never learns of a version
  it cannot pull yet.
- Only `tag_name` is used, and only when it is `vX.Y.Z` (three numbers). The page's link is built by the server,
  `https://github.com/eboudrant/wax-player/releases/tag/vX.Y.Z`, never taken from the answer. The release notes themselves are not
  shown in the page: the link opens them on GitHub (no Markdown from the network in the page).
- The result is kept in `data/update-check.json` (checked at, latest version, ETag), so a restart does not ask again.
- **The version that runs** is `config.VERSION` (`WAX_VERSION`, set by the image build): `0.9.4` for a release, `main-<sha>` for
  the `main` image, `dev` from a checkout. The notice is only for a release: `main` and `dev` see the latest release in Settings,
  never the card.
- Compared as three numbers (`0.10.0` is newer than `0.9.9`).

### When it does not ask

- **Offline mode** (`--offline`, `METADATA_ONLINE=0`, or "no" to online info in the first-run wizard): never.
- **The switch** in Settings > Updates, "Tell me about new versions", on by default. Saved in `settings.json`. `UPDATE_CHECK=0` in
  the environment turns it off and locks the switch, like `METADATA_ONLINE`.
- The test suites and the Docker smoke test never reach GitHub (a pretend GitHub in the tests, the switch off in the smoke test).

### The card

The notification card the app already has (`actionToast`, the one for a new album), with the wax-player icon in place of a cover:

> **New version** · wax-player 0.9.5 is available · You have 0.9.4.
> [What's new] [Update] (or [How to update]) [x]

- It shows once per page load at most, and once a day per browser. "x" or swiping it away means "not this version": it comes back
  for the next one. Kept per browser (`localStorage`), so a phone that dismissed it does not hide it on the computer.
- **What's new** opens the release on GitHub. **Update** appears only when the NAS task is there and the page is on the local
  network (see B). Otherwise **How to update** opens Settings > Updates.
- The Settings row for Updates keeps a small badge "0.9.5" until the update is done, whatever the card did.

### Settings > Updates

An eighth category, in a new group **wax-player** at the end of the list. It takes the place of the version line under the list.
Row summary: "0.9.4 · up to date", or "0.9.5 available" with the badge.

The page, in order:

1. **Version**: "0.9.4, running since Dec 18". **Latest release**: "0.9.5, Dec 20 · What's new". "Checked 2 hours ago · Check now".
2. **Tell me about new versions** (switch). Under it: "Checks GitHub once a day, and when you open Settings" (since 2026.6, at
   most every 10 minutes, whoever opens it). Nothing about the owner or the music is sent. In offline mode the switch is off and greyed, with "Offline mode: wax-player does not go online."
3. **Update**:
   - With the NAS task: **Update to 0.9.5** and "The music stops for about a minute. Your data is backed up first." Under it:
     "Update task on the NAS: seen today at 03:10."
   - Without it: the three steps in Container Manager (Stop, YAML Configurations: change the number, Save and start), a link to the
     guide, and "To update from this page instead, set up the update task once: [guide, section 4]".
   - On a computer (not Docker, `dev` or a checkout): "Update with git pull, or the way you installed it." No button.
4. **Last update**: "Updated from 0.9.4 to 0.9.5 on Dec 20 at 21:04", or "The update to 0.9.5 did not work. Back on 0.9.4: the new
   version did not answer within 10 minutes. Nothing was lost." with "Show details" (the script's last lines).

"Find a setting" gets entries for Version, Latest release, Tell me about new versions, Update now, with the words "update, upgrade,
release, new version, nas, docker, container".

## B. Update from the page on a Synology

### The choice

| Way | What it needs | Verdict |
|---|---|---|
| The Docker socket in wax-player (`/var/run/docker.sock`), wax-player updates itself | nothing in DSM | **No.** Whoever controls the socket is root on the NAS. One bug in a web app with no login would be enough. |
| Watchtower (another container, with the socket) | a second container with root powers, a third-party image | **No.** Updates by itself whenever it likes, even in the middle of an album, and only for `latest`: the version would no longer be pinned. |
| Container Manager's own "update available" | nothing | **Not possible.** It only knows tags like `latest`, and still needs clicks in DSM. Stays the way by hand. |
| DSM's API from the container (an admin's login stored in wax-player) | an admin password in the data folder | **No.** Worse than the socket. |
| SSH from the container to the NAS, with a key limited to one command | SSH turned on, a key, `authorized_keys` | **No.** More to set up and more to go wrong than the next line. |
| `latest` on the NAS plus a nightly `docker compose pull && up -d` | a Task Scheduler job | **No.** Not chosen by anyone, at night, and the file no longer says which version runs. |
| **A request file and a Task Scheduler script of ours** (chosen) | one script file and one task, once | **Yes.** wax-player can only ask for a number. The script, which wax-player cannot change, decides, checks, and does the same steps as the guide. |

### How it works

```
 page                     wax-player (container)          data folder              DSM Task Scheduler (root, every 5 min)
 Update to 0.9.5  ----->  checks, writes  ------------->  update/request "0.9.5"  ---> wax-update.sh
 (LAN, confirmed)                                                                       checks 0.9.5, pulls the image,
                                                                                        changes the number, up -d,
 reloads when back  <---  new container starts  <-------  update-nas/result.json <--- waits for /api/status, else goes back
```

1. **The page**: the button is shown only when the task was seen (below) and the page is on the local network. A confirmation
   window: "Update to 0.9.5? The music stops for about a minute. Your data is backed up first, and wax-player goes back to 0.9.4
   by itself if 0.9.5 does not start." [Cancel] [Update].
2. **The server** (`POST /api/update`, JSON only): refused through the Cloudflare tunnel (`trash.through_tunnel`, as for Restore
   and the trash); `confirm` must be the version itself; the version must be the latest release the check found and newer than
   the one that runs. It writes `data/update/request` with that number only, atomically.
3. **The script** (`tools/wax-update.sh`, attached to each release, copied once into the project folder `docker/wax-player`),
   every 5 minutes:
   - reads at most 32 bytes of `update/request`, only if it is a plain file (not a link, not a pipe); removes it right away, so a
     failed update is never tried again in a loop;
   - accepts it only if it matches `^[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}$` and is newer than the version in the project's file;
     anything else is refused, and the file's content is never written back, echoed or run;
   - finds the project's file next to itself (`docker-compose.yml` or `compose.yaml`), which must have **exactly one** line
     `image: eboudrant/wax-player:X.Y.Z`. The image name is written in the script, never read from the request;
   - writes `update-nas/status.json` "pulling 0.9.5", then `docker pull eboudrant/wax-player:0.9.5`. If that fails, nothing changed:
     the music never stopped;
   - keeps a copy of the file (`docker-compose.yml.before-0.9.5`), changes the number on that one line, then
     `docker compose -p <the project's name> up -d` (the name read from the running container's Compose label, so Container
     Manager's project is the one that changes);
   - waits for `http://127.0.0.1:<port>/api/status` to answer with `"version": "0.9.5"` (port from the container's own
     `HTTP_PORT`, 8780 otherwise), up to 10 minutes: the first start of a new version backs the data up before it opens it;
   - **if it does not answer**: puts the old file back, `up -d` again (the old image is still on the NAS, so it takes seconds),
     checks that the old version answers, and writes "back on 0.9.4" with the reason;
   - writes `update-nas/result.json` (from, to, outcome, time, the last log lines) and keeps a log in the project folder
     (`wax-update.log`, the last 500 lines).
4. **Back in the page**: while it waits, the page says "Waiting for the NAS (it looks every 5 minutes)", then "Updating...", and
   reloads by itself when the server answers again (as after a Restore). After the reload, a card: "Updated to 0.9.5", or the
   failure in a window with what happened.

If the task has not picked the request up after 15 minutes, the server removes it and the page says the NAS task did not answer.

### Is the task there?

The script writes `update-nas/agent.json` (script version, last seen) the first time it runs and then once a day: a file written every
5 minutes could keep the NAS's disks awake. The button shows when the script was seen in the last 36 hours. The script's own
version lets Settings say "a newer update script exists" when a release changes it; the script never updates itself (root running
code fetched from the network is what this design avoids).

### Security

- **Who can update**: anyone who can open the page on the local network (wax-player has no login), never through the tunnel. The
  worst they can do is move the NAS to the newest official release, the step the owner would take anyway, with the same backup
  and the same way back. No older version, no other image, no other tag can be asked for.
- **Other web sites**: a page elsewhere cannot send the request (JSON only, no CORS: the rule every POST already follows).
- **What root trusts in the data folder**: one line, read with a size limit, checked by a strict pattern; nothing from it is run,
  passed to a shell unquoted, or written anywhere. The data folder belongs to wax-player's user, so the script treats it as
  hostile:
  - it reads `update/request` from inside `update/` (a subshell that went there and checked where it is), only a plain file, at
    most 32 bytes (with a 5 s limit, in case it is a pipe), and removes it;
  - it never writes in a folder wax-player can write in: a file written by root there could be swapped for a link at the wrong
    moment. Its own files go in `update-nas/`, a folder it makes and owns, not writable by wax-player's user. It goes into that
    folder (cd) and checks that it is the right one and its own before writing, so a folder renamed or a link put in its place
    later cannot send a write elsewhere. If wax-player's start gives the whole data folder to its user again (the entrypoint
    does when the owner changed), the script removes that folder and makes it again;
  - it never follows anything else in the data folder.
- **Where the script lives**: in the project folder, which is **not** mounted in the container, so wax-player cannot change the
  code root runs. The data folder (`/data`) never holds anything root runs.
- **The data folder's path** comes from `docker inspect` (the `/data` mount of the running container, set by root when Compose made
  it), not from a file wax-player writes.
- **One update at a time**: a lock in `/tmp`; a second run while one is going does nothing.
- The script uses `set -eu`, quotes every value, and needs only `docker`, `curl`, `sed`, `grep` (all on DSM 7.2).

### Failure and going back

| What fails | What happens | The music |
|---|---|---|
| The pull (wrong number, no internet, Docker Hub down) | nothing changes; the result says why | keeps playing |
| The new container does not start or does not answer in 10 minutes | the old number is put back, the old container starts | stops a few minutes |
| The old one does not answer either | the result says so; the page cannot show it, so the log and Container Manager do | stopped |
| The data looks wrong in the new version | by hand: Settings > Backup, the backup "before a new version" (made at its first start) | |
| The new version works but you want the old one | by hand: the old number in YAML Configurations, as in the guide | |

Old images stay on the NAS (Container Manager > Image can remove them): going back never downloads anything.

### What the owner sets up in DSM, once

1. **File Station**: put `wax-update.sh` (from the release page, or the repository's `tools/`) in `docker/wax-player`, next to the
   project's file.
2. **Control Panel > Task Scheduler > Create > Scheduled Task > User-defined script**:
   - General: name `wax-player update`, user **root**.
   - Schedule: daily, every **5 minutes**, from 00:00 to 23:55.
   - Task Settings: `bash /volume1/docker/wax-player/wax-update.sh`. No e-mail.
3. **Run** it once (select it, Run). Within a minute Settings > Updates says "Update task on the NAS: seen just now".

To stop updates from the page: disable or delete the task. The `install-on-synology` skill gets a step for this, optional, after
the first start; it shows the task's settings and lets the owner press Create.

### Pinned, still

The NAS keeps a version by number. The script changes that number, as the guide's steps do, so Container Manager's YAML tab always
says which version runs, and going back is putting the old number back. A project on `latest` or `main` is refused by the script
("the project follows latest, not a version number").

## What changes

| Where | What |
|---|---|
| `server/updates.py` (new) | the check, its cache and switch, the request, the task's files, `public()` for the page |
| `.github/workflows/release.yml` | the GitHub release after the image push, with `wax-update.sh` attached |
| `server/handler.py` | `GET /api/update`, `POST /api/update/settings`, `/check`, `/api/update` (LAN only) |
| `static/js/updates.js` (new) | the card, the Settings page, the wait and the reload, the result card |
| `static/index.html`, `settings.js` | the Updates category and page, `INDEX` entries; the version line moves into it |
| `tools/wax-update.sh` (new) | the script for DSM |
| `demo/fake-api.js`, `tests/screenshots/fixtures.js` | the endpoints, with fake versions |
| `docs/install-synology.md`, `docs/nas-deployment.md`, both `skills/*/SKILL.md`, `README.md` | the task, the notice, updating from the page |
| `tests/test_updates.py` | against a pretend GitHub: versions compared, offline, switch, cache, ETag, bad tags; the request (LAN, confirm, only the latest, newer) |
| `tests/test_wax_update_script.py` | the script with a pretend `docker` and `curl` on `PATH`: bad requests refused (a link, a long file, `0.9.5; rm`, `latest`, an older version), the file changed on its one line, going back when the new version does not answer, the result files written through a rename |

## Not in this change

- Updating by itself at night: possible later with the same script (a setting the script reads), not asked for now.
- Other NAS: the script only needs Docker Compose and something that runs it every few minutes (cron on Unraid, QNAP, TrueNAS).
  The guide says so; only Synology is described step by step.
- A pop-up for `main` images (they change at every merge).

## Not tried yet

- The real Container Manager after a file changed from a script: Container Manager reads the project's file from its folder, and
  `sudo docker compose up -d` there is already the guide's SSH way, but its page may need a refresh to show the new number.
- Task Scheduler's shortest repeat on the owner's DSM (5 minutes is offered on DSM 7.2).
