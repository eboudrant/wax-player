# feat: a backup before each new version, and releases tested as a NAS runs them

## Intent
An update on the NAS can always be undone, with its data.

Prompts summary:
- "a simple setup, non risky", "a path forward for future updates", then "Yes, go ahead" to the plan: this is its change B.

## Design
- The first start of another released version than the last one makes a backup before it opens the databases, so the zip
  holds the data exactly as the old version left it. Going back to an older version does the same.
- The version that opened the data last is kept in `data/last-version`. A checkout ("dev") neither reads nor writes it.
- These backups are named `wax-player-before-update-<date>.zip`, shown as "before a new version" in Settings > Backup, and
  restored like the others. The last 5 are kept, apart from the daily ones.
- A backup that fails (a full disk) is reported in the log and in Settings, does not keep the music from playing, and is tried
  again at the next start.
- The release workflow now builds the image and runs the NAS smoke test before it tags or pushes anything. A dry run runs the
  test too.

## Changes
- `server/backup.py`: `before_new_version`; `make_zip` can read databases the server has not opened.
- `server.py`: called between a pending restore and the opening of the databases.
- `static/js/backup.js`: the label.
- `.github/workflows/release.yml`: smoke test first. `tests/docker-smoke.sh`: starts another version on the same data.

## Verification
- 3 new tests in `tests/test_backup.py` (one fails if the data is opened before the backup).
- `tests/docker-smoke.sh` on the image built here: passes. On the published image without the change: fails, as it should.
- Full Python suite: 351 OK. Screenshot tests for Backup: no visual change. ruff clean.
- The changed release workflow has not run yet: a dry run comes before the 0.9.0 release.

## Files modified
- `server/backup.py`, `server.py`, `static/js/backup.js`, `.github/workflows/release.yml`, `tests/docker-smoke.sh`,
  `tests/test_backup.py`, `README.md`, `docs/install-synology.md`, `CLAUDE.md`
