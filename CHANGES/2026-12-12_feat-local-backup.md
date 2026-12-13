# feat: backups of your own data to a local folder, every day and on demand; download and restore

## Intent
A backup option, first to a local folder, then (next PR) to Google Drive, both possible at once.

Prompts summary:
- "add a backup option to google drive"
- "can we do multiple option, local backup and google drive backup"
- "go build it": the local folder first as its own PR, Google Drive on top of it

## Design
- What: one zip of the owner's own data. `user.db` (likes, tags, plays, the listening history, album loudness, chosen
  covers), the images of covers chosen online (their only copy is `data/art`; the files' own art is made again by a
  scan), `settings.json`, `queues/`, `data/.env`, and a `manifest.json`. `library.db` only when asked: it is a cache,
  and the zip stays a few MB. The databases are copied with SQLite's backup API, consistent while the server writes.
- Where: `BACKUP_DIR` (default `data/backups`), or a folder chosen in Settings (checked: a full path, made, writable).
  On a NAS, another share mounted in Docker; Hyper Backup or Cloud Sync can take it from there.
- When: every day at a set time (03:30) and with "Back up now". The day's attempt counts even when it fails, so a
  broken folder is retried the next day, not every minute; the error shows in Settings.
- Kept: the last 30 (5, 10, 30, 90). Only wax-player's own `wax-player-backup-<date>.zip` names are ever removed. A
  zip is written as a hidden `.part` file and renamed, never left half-written.
- Restore: from the list, two steps, the word `RESTORE` typed and checked again on the server; LAN only (the
  Cloudflare headers, as for the trash). First the current data is backed up (`wax-player-before-restore-*`, the last
  5 kept), then the zip is checked (a manifest, a `user.db` that passes `PRAGMA integrity_check`, only expected file
  names: no `..`, no absolute paths) and unpacked into `data/restore-pending`. The server then starts itself again with
  `os.execv` (same command, same process: Docker, launchd or a terminal alike), and at start, before the database
  opens, `apply_pending` moves the files into place (dropping the old `-wal`/`-shm`, which must not be replayed over a
  restored file). The page waits for the server and reloads.
- Download: a backup from the list (LAN only).
- Google Drive comes next, as another destination beside this one, with the same zip.

## Changes
- `server/backup.py` (new): settings, `make_zip`, `prune`, `run`, `list_local`, `restore`, `apply_pending`,
  `_restart`, the daily thread.
- `server/config.py`: `BACKUP_DIR`. `server.py`: `apply_pending` before the database opens, the daily thread.
- `server/handler.py`: `GET /api/backup`, `GET /api/backup/download/<name>`, `POST /api/backup/settings`, `/now`,
  `/restore`.
- `static/js/backup.js` (new), `static/index.html`: Settings > Backup. `static/js/settings.js`: the typed confirmation
  takes an icon.
- `demo/fake-api.js`, `tests/screenshots/fixtures.js`: backups, pretended (the demo refuses a restore).
- README (Configuration, Backups, Data storage), `docker-compose.synology.yml` (a backup share, commented),
  `skills/install-wax-player/SKILL.md` (backups, the upgrade step), `CLAUDE.md` (code map).

## Verification
- `tests/test_backup.py` (7): what the zip holds and a consistent copy of an open database, keeping the last N (and
  never other files), run and settings (bad values refused, another folder, off), the daily due time, a restore
  backed up first and applied at the next start (likes, queues, a chosen cover back), damaged, strange and escaping
  zips refused, the API (LAN only through the tunnel headers, the typed word, download).
- `tests/demo.test.js`: backups in the demo. Screenshot test "settings: backups ...": the panel (desktop and phone),
  a setting saved, the restore dialog with exactly RESTORE.
- End to end with a real server (localhost only, throwaway data): a like, Back up now, another like, a restore with
  the wrong word refused, then with RESTORE: the server started again in the same process within 3 s, only the first
  like left, the safety backup listed. The panel looked at in the app.
- Full suite, ruff, bandit.

## Files modified
- `server/backup.py`, `server/config.py`, `server/handler.py`, `server.py`
- `static/js/backup.js`, `static/js/settings.js`, `static/index.html`
- `demo/fake-api.js`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, screenshots
  `settings-backup.png` (new), `settings-sync.png` (a pixel lower)
- `tests/test_backup.py`, `tests/demo.test.js`
- `README.md`, `docker-compose.synology.yml`, `skills/install-wax-player/SKILL.md`, `CLAUDE.md`
