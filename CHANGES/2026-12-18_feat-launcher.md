# feat: a launcher in the image, and signed releases it can update to

## Intent
Pull request 1 of `docs/self-update.md`: what wax-player needs to update itself as Roon does in Docker, without the DSM task and without a
Docker socket. The page does not use it yet (pull request 2).

Prompts summary:
- "is there not an easier way than running a script every 5min? seems hacky", "roon was different and auto update"
- The plan, and its three picks (sign the releases, retire the script, a later switch for updates by itself): "OK, build it"

## Design
The whole design: `docs/self-update.md`. What was settled while building:
- **The app asks through a pipe**, at most 64 bytes a line, and reads the answers in `/code/state.json`. The pipe survives a restore's
  `os.execv`, is not passed on to ffmpeg, and cannot be opened from outside, even by the app's own user.
- **The signature stays with each version** and is checked again at every start, with the SHA-256 of every file and no file more. Damaged:
  the version before, else the image's.
- **The new version is noted before the old one is stopped.** If that cannot be written (a full disk), nothing is stopped. A launcher that
  cannot write its state runs what it knows, and does not fail.
- **`skipped`** in the state: versions that failed or that the owner went back from, for the page not to offer them again by itself.
- Each version runs in a session of its own, so the ffmpegs it leaves behind are ended with it.
- Off without a key in the image, with `PUID=0`, for `main` images, and with `--user` (no launcher then): the image's code runs, as before.

## Changes
- `launcher/launcher.py` (new): the container's first process. `launcher/runtime.json` (new): what the image offers the app's code, and the
  SHA-256 of the image's files, so that a test asks for a decision when one changes.
- `tools/make_release.py` (new): the zip, `release.json`, the signature, and the launcher's own check of them.
- `server/launch.py` (new), `server.py`: tells the launcher it listens.
- `Dockerfile`: the launcher, `openssl` by name, `/code`; `/app` is root's (it was the image user's, who could change the code).
  `docker-entrypoint.sh`: starts the launcher for `python3 server.py`, anything else as before.
- `release.yml`: the `release` environment, the files made and signed before the tag, attached to the release; the last release is started
  on this version's data. `docker.yml`, `ci.yml`: the update smoke test, the launcher in the security scan.
- `docs/self-update.md`: OK'd, "Making the key". `README.md`, `CLAUDE.md`.

## Verification
- `tests/test_launcher.py` (29): the real launcher in its own process, a pretend GitHub, a key made for the test. Good updates, back and
  forward; downloads cut short, endless, missing, sent elsewhere; wrong signature, checksum, names, version; a newer runtime; versions that
  do not load, end at once, never answer, end later; power cuts; damaged files; a lost or unwritable state; odd requests.
- `tests/docker-update-smoke.sh` (new), in the real image: an update as the NAS user with the backup first, a broken version left again, the
  same version after a stop and in a new container, and ten things the app's user must not be able to do.
- `tests/docker-smoke.sh`, also going back to the published 0.9.5 on the same data. The other unit tests, ruff, bandit.
- `make_release.py` in a scratch clone with a throwaway key: refused without the matching public key, then accepted.
- Not tried: the Release workflow itself (it needs the owner's key), and a real Synology.

## Files modified
- `launcher/launcher.py`, `launcher/runtime.json`, `tools/make_release.py`, `server/launch.py` (new), `server.py`
- `Dockerfile`, `docker-entrypoint.sh`, `.dockerignore`
- `.github/workflows/release.yml`, `.github/workflows/docker.yml`, `.github/workflows/ci.yml`
- `tests/test_launcher.py`, `tests/docker-update-smoke.sh` (new), `tests/docker-smoke.sh`
- `docs/self-update.md`, `README.md`, `CLAUDE.md`, `CHANGES/2026-12-18_feat-launcher.md`
