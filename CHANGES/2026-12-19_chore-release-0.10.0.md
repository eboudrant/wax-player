# chore: version 0.10.0 for the release, and the key releases are signed with

## Intent
Release 0.10.0: the first version that updates itself from its page, without a task on the NAS.

Prompts summary:
- "Is there not an easier way than running a script every 5 min?", "Roon was different"
- "ok key stuff is done" (the signing key, made by the owner)

## Design
Since 0.9.5:
- wax-player updates itself: the Update button downloads a signed release while the music plays, restarts into it, and the version
  before comes back if it does not start. Go back does the same by hand (PRs 137, 138, 140).
- A FLAC seek no longer lands in the wrong place when audio bytes look like a frame (PR 139).
- A tab opened while the library loads is kept (PR 142).
- Tests that failed now and then (PRs 141, 142).

**The key.** `launcher/release-key.pub` is the public half: the launcher in the image checks each release's signature with it. The
private half is only in this repository's `release` environment, which only `main` can use, and in the owner's password manager.
Releases can no longer be changed once published.

**Getting to 0.10.0** is done the old way, once: the number in the project's file. An older image has no launcher.

## Changes
- `launcher/release-key.pub` (RSA, 3072 bits).
- 0.10.0 in `.claude-plugin/plugin.json`, `docker-compose.synology.yml`, `docs/install-synology.md`, `docs/nas-deployment.md`
  and both `SKILL.md` (`tests/test_install_docs.py` keeps them the same).
- `docs/self-update.md`: its status.

## Verification
- The public half was compared with the private one before that was deleted from the computer.
- `tests.test_install_docs`, `tests.test_launcher` and `tests.test_updates` pass; the PR's CI.
- Before the release: a dry run of `release.yml` on `main`, which signs the files and checks them as the launcher will. After:
  `tests/docker-smoke.sh eboudrant/wax-player:0.10.0`.

## Files modified
- `launcher/release-key.pub`, `.claude-plugin/plugin.json`, `docker-compose.synology.yml`, `docs/install-synology.md`,
  `docs/nas-deployment.md`, `docs/self-update.md`, `skills/install-on-synology/SKILL.md`, `skills/install-wax-player/SKILL.md`,
  `CHANGES/2026-12-19_chore-release-0.10.0.md`
