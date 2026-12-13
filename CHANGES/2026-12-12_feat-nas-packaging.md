# feat: NAS packaging: the container runs as your NAS user (PUID/PGID) in your time zone; a Synology guide

## Intent
Make wax-player easy to install and keep on a NAS, with instructions.

Prompts summary:
- "start working on nas packaging and instructions" (the third of three tasks in serial)
- the plan shown (PUID/PGID, TZ, a clearer compose file, a Synology guide, a smoke test; no native .spk for now),
  then "Yes, build it"

## Design
- Folder ownership: the image always ran as uid 999, so a NAS data folder had to be `chown`ed to 999 by hand. Now
  the container starts as root only to give the data folder (and a separate backup folder) to `PUID:PGID`, then
  runs the server as that user with `setpriv` (util-linux, already in the image). The usual NAS convention
  (linuxserver-style). Only when the folder's owner differs, so a large cover cache is not walked at each start; a
  share that refuses `chown` is reported, not fatal. Without PUID/PGID: 999:999 as before, so existing installs keep
  working. Started with `--user`: that user, the entrypoint changes nothing. The music folder is never touched.
- Time zone: the image had no tzdata and ran on UTC, so the 03:30 backup ran at 03:30 UTC. tzdata is in the image
  and `TZ` is set in the compose file.
- The compose file: the values to change marked `<--` (ids, time zone, shares), with how to find them.
- `docs/install-synology.md`: folders, the user's ids, the Container Manager project (or SSH), first start and what
  to check when no player shows up (network, the DSM firewall's TCP 8780 and UDP 1900, `RENDERER_HOSTS`), updating
  (SSH, the surest, or the Container Manager steps, checked with the version now shown at the bottom of Settings),
  backups and Hyper Backup, remote access (no login in wax-player: never forward the port; Cloudflare Tunnel with
  Access, Tailscale, the DSM reverse proxy on the LAN only), troubleshooting, and other NAS (QNAP, Unraid, TrueNAS,
  a Raspberry Pi).
- The version at the bottom of Settings (from `/api/status`): the guide uses it to check that an update took.
- A smoke test of the image (`tests/docker-smoke.sh`), run in `docker.yml` on pull requests and before every push:
  a generated FLAC scanned from a read-only `/music`, the server running as PUID (not root), `library.db` owned by
  PUID:PGID, `TZ` applied, a backup made, the music not writable.
- Not done: a native Synology package (.spk) from Package Center; Docker covers it, and an .spk is much more to
  build and keep working across DSM versions.

## Changes
- `docker-entrypoint.sh` (new), `Dockerfile` (tzdata, `TZ=UTC`, the entrypoint, no `USER` line: the server still
  never runs as root).
- `docker-compose.synology.yml`: PUID, PGID, TZ, the marked lines.
- `docs/install-synology.md` (new).
- `static/index.html`, `static/js/settings.js`: the version at the bottom of Settings; `tests/screenshots/fixtures.js`
  and `views.spec.js`.
- `tests/docker-smoke.sh` (new), `.github/workflows/docker.yml` (build for the test, run it, then push).
- README (Docker options, the settings table), `skills/install-wax-player/SKILL.md` (PUID/PGID/TZ, the guide),
  `CLAUDE.md`.

## Verification
- The image built locally (Docker Desktop, arm64). `sh tests/docker-smoke.sh wax-player:nas-test` passed: started and scanned
  a FLAC, the server runs as PUID 1234, `library.db` belongs to 1234:4321, TZ Asia/Tokyo gives JST, a backup zip is written,
  `/music` is read-only.
- The smoke test keeps `/data` in a named volume: on Docker Desktop a shared Mac folder gives files a non-root process
  creates to root (seen as 0:0 inside the container), so the ownership check could not pass there. A named volume
  behaves as a NAS disk does (the file belonged to 1234:4321).
- Upgrade case: a data volume written by the old image (owned by 999:999) started with PUID=1026 PGID=100: everything
  under `/data` belongs to 1026:100 after the start, the server runs as 1026.
- Screenshot tests (`-g settings`: 18 passed, the version line asserted), the full Python suite (280 OK), ruff format and check.
- Not tried on a real Synology yet.

## Files modified
- `Dockerfile`, `docker-entrypoint.sh`, `docker-compose.synology.yml`
- `docs/install-synology.md`
- `static/index.html`, `static/js/settings.js`
- `tests/docker-smoke.sh`, `.github/workflows/docker.yml`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`
- `README.md`, `skills/install-wax-player/SKILL.md`, `CLAUDE.md`
