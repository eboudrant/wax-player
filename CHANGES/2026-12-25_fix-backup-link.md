# With a PIN: a backup for a browser, and who can set one

## Intent
What a second look at the admins' PIN found.
**Prompts summary:** the admin PIN, reviewed and finished.

## Design
- A client that is no web page has a browser keep a backup, and that browser does not know the PIN: the admin was refused their own file. `POST /api/backup/link {"name"}`,
  an admin's request, answers the file's address with a key: for that file alone, for two minutes, on the local network only. Not once: some browsers ask twice. Keys are kept as hashes in memory and are not in the log.
- Without a PIN everybody saw "Set a PIN", but the server takes the first one from an admin only: the others read "An admin can set one."

## Changes
- `server/admins.py` (`link`, `opens`), `server/handler.py`; `static/js/admins.js`, `profiles.js`.

## Verification
- `test_admins.py`: the link opens its file twice, no other address, not from elsewhere, not later; Sam cannot ask for one.
- `views.spec.js`: Sam sees no button, the admin does.

## Files modified
- `server/admins.py`, `server/handler.py`, `static/js/admins.js`, `static/js/profiles.js`, `tests/test_admins.py`, `tests/screenshots/views.spec.js`
