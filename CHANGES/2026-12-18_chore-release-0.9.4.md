# chore: version 0.9.4 for the release

## Intent
Release 0.9.4 with everything merged since 0.9.3, so the NAS gets it.

Prompts summary:
- "After the meters fix", then "Wait for updates"
- "updates should merge soon, deploy then"

## Design
Since 0.9.3:
- Artist names in the player bar and Now Playing lead to the artist's page (PR 124).
- Searching an artist's name shows their albums first, then their own tracks; tracks follow the selected tag (PR 126).
- Edit an album's title, artist, year, genres and cover, the files left alone (PR 125).
- A newly copied album reaches the open wall with its cover and gets its album info at once (PR 129).
- Settings in categories, each a page, with a search (PR 127).
- Failed checks leave a page on the pull request (PR 128).
- Recent is the default sort; the sort menu is readable in every theme (PR 130).
- The VU meters show the music's own level, never the volume (PR 131).
- A "new version" card, Settings > Updates, and on a Synology an Update button backed by an optional Task Scheduler
  script (PR 132). The release workflow now creates the GitHub release after the image is on Docker Hub.

## Changes
- 0.9.4 in `.claude-plugin/plugin.json`, `docker-compose.synology.yml`, `docs/install-synology.md`, `docs/nas-deployment.md`
  and both `SKILL.md` (CLAUDE.md: bumped at each release; `tests/test_install_docs.py` keeps them the same).

## Verification
- The PR's CI. After the release: `tests/docker-smoke.sh eboudrant/wax-player:0.9.4`.

## Files modified
- `.claude-plugin/plugin.json`, `docker-compose.synology.yml`, `docs/install-synology.md`, `docs/nas-deployment.md`,
  `skills/install-on-synology/SKILL.md`, `skills/install-wax-player/SKILL.md`, `CHANGES/2026-12-18_chore-release-0.9.4.md`
