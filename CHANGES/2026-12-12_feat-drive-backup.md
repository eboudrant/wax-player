# feat: backups to Google Drive too, connected with a code entered at google.com/device

## Intent
The second backup destination, beside the local folder (PR 92), both possible at once.

Prompts summary:
- "add a backup option to google drive"
- "can we do multiple option, local backup and google drive backup"
- "go build it", then "Merge, then Drive"

## Design
- Connecting without a browser on the NAS: the OAuth device flow. The owner pastes a Google API client of their own
  (type "TVs and Limited Input devices"; a public project cannot ship one) in Settings, clicks Connect, and enters the
  code shown at google.com/device from any phone or computer. A thread polls Google (`authorization_pending`,
  `slow_down`, `access_denied`, `expired_token`) and the page looks every 3 s while the code is shown.
- Narrow access: the `drive.file` scope (and `openid email`, to show which account): wax-player sees only the files it
  created. Backups go to a "wax-player backups" folder it makes once.
- Secrets: the client secret and the tokens stay in `data/google-drive.json` (mode 0600). The page gets only whether
  it is set up, connected, the account and a pending code. The file is never in a backup, so a restore cannot bring
  back another account's access. Disconnect revokes at Google and forgets the tokens; the backups stay in the Drive.
- One zip per run, sent to each destination that is on (a temporary one when the local folder is off). One failing
  does not stop the other; each has its own last result and error in Settings. The Drive keeps its own count
  (`drive_keep`); only wax-player's backup names are removed there, and the safety copies of a restore stay local.
- Uploads are resumable (one PUT), so a backup with the library cache is not limited to a multipart upload's 5 MB.
- An expired access token is refreshed; a refused refresh (`invalid_grant`: revoked, or an app left in "Testing",
  whose access expires after 7 days) says to connect again. The README says to publish the app for that reason.
- The list shows both destinations, newest first, with an icon for each; a Drive backup is restored the same way
  (downloaded, then the same checks and restart), and is not offered for download (it is in your Drive).
- Standard library only (urllib), the endpoints moved to a fake server in tests.

## Changes
- `server/gdrive.py` (new): client, device flow, tokens, folder, upload, list, delete, download.
- `server/backup.py`: `drive_on`, `drive_keep`, `run` to both destinations, `prune_drive`, `list_drive` (cached a
  minute), `restore_drive`; the daily run when either destination is on.
- `server/handler.py`: `drive` in `GET /api/backup`; `POST /api/backup/drive/client`, `/connect`, `/disconnect`;
  restore with `where: drive`.
- `static/js/backup.js`: the Google Drive card (set up, the code, connected), Back up now for both, the merged list.
- `demo/fake-api.js` (Drive not set up, connecting refused), `tests/screenshots/fixtures.js` (connected, or a code).
- README "Backups to Google Drive" (the Google Cloud steps), install guide, CLAUDE.md.

## Verification
- `tests/test_gdrive.py` (7) against a pretend Google on localhost: the device flow (pending, then tokens; the scope
  is `drive.file`, never the whole Drive; no secret or token in the page's state; the file is 0600), access refused,
  uploads into one folder made once and the last N kept, both destinations with the Drive failing (the local backup
  still made, the error kept), an expired access token refreshed, a restore from the Drive, the tokens never in a
  backup and Disconnect revoking them.
- Screenshot tests: the connected card and the merged list, the code to enter; the local backup test with the list.
- Not tried against the real Google: that needs the owner's own API client.
- Full suite, ruff, bandit.

## Files modified
- `server/gdrive.py`, `server/backup.py`, `server/handler.py`
- `static/js/backup.js`
- `demo/fake-api.js`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, screenshots
  `settings-backup.png`, `settings-backup-drive.png` and `settings-backup-drive-code.png` (new)
- `tests/test_gdrive.py`
- `README.md`, `skills/install-wax-player/SKILL.md`, `CLAUDE.md`
