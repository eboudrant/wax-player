# fix: the latest release is asked for again after a new image; version 0.10.1

## Intent
A small release, to try the first update wax-player makes by itself. It carries one fix, found on the NAS just after it got 0.10.0:
Settings > Updates called 0.9.5 "the latest release" while 0.10.0 was running.

Prompts summary:
- "Yes, in that order" (0.10.0, then a small 0.10.1 to try the Update button, then automatic updates).

## Design
- **The check was out of date.** GitHub is asked once a day. After a new image, the last check can be older than the version that runs.
  The server now asks once more after a start on a version later than the latest one it knows.
- **Once per start only**, about a minute after it. If GitHub still names an older release, the next question is a day later, as before.
- **Nothing else changes** in what is sent, or when the check is off or offline.
- **The pictures with "What's new".** Now and then a fresh Chrome sets these words one pixel wider (see `2026-12-19_fix-start-keeps-place.md`).
  The confirmation window had the same: every picture of the new versions tests allows 250 pixels. Their words are still compared exactly.

## Changes
- `server/updates.py`: `check` asks when the version that runs is later than the latest one known, once after the start.
- `tests/test_updates.py`: a start on a later version asks once, then no more.
- `tests/screenshots/views.spec.js`: `WHATS_NEW`, the allowance of these pictures.
- 0.10.1 in `.claude-plugin/plugin.json`, `docker-compose.synology.yml`, `docs/install-synology.md`, `docs/nas-deployment.md` and both
  `SKILL.md`.

## Verification
- The new test fails without the fix. `tests.test_updates` and `tests.test_install_docs` pass; `ruff` passes; the page tests of the new
  versions pass.
- After the release: the NAS updates from 0.10.0 to 0.10.1 with its Update button.

## Files modified
- `server/updates.py`, `tests/test_updates.py`, `tests/screenshots/views.spec.js`
- `.claude-plugin/plugin.json`, `docker-compose.synology.yml`, `docs/install-synology.md`, `docs/nas-deployment.md`,
  `skills/install-on-synology/SKILL.md`, `skills/install-wax-player/SKILL.md`
- `CHANGES/2026-12-19_fix-check-after-update.md`
