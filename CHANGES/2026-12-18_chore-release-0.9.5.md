# chore: version 0.9.5 for the release

## Intent
Release 0.9.5 with the Random sort, and use it to try the update from wax-player's page on the NAS for the first time.

Prompts summary:
- "Once feature is built and merged we release a new version and test auto-update."
- "Yes, merge and release"

## Design
Since 0.9.4:
- A Random sort and a shuffle button for the albums (PR 135).

## Changes
- 0.9.5 in `.claude-plugin/plugin.json`, `docker-compose.synology.yml`, `docs/install-synology.md`, `docs/nas-deployment.md`
  and both `SKILL.md` (CLAUDE.md: bumped at each release; `tests/test_install_docs.py` keeps them the same).

## Verification
- `tests.test_install_docs` passes; the PR's CI. After the release: `tests/docker-smoke.sh eboudrant/wax-player:0.9.5`, then the
  update from 0.9.4 to 0.9.5 with the NAS's Update button.

## Files modified
- `.claude-plugin/plugin.json`, `docker-compose.synology.yml`, `docs/install-synology.md`, `docs/nas-deployment.md`,
  `skills/install-on-synology/SKILL.md`, `skills/install-wax-player/SKILL.md`, `CHANGES/2026-12-18_chore-release-0.9.5.md`
