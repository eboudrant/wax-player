# Two small things of the server

## Intent
**Prompts summary:** correct two small points found while the server's code was read.

## Design
- **The component lab is for home only.** The page's files are served at the outside port by their plain names. Nothing that the page asks for changes.
- **After a restore, the backup's `.env` counts at once.** wax-player reads that file before anything else, so before a waiting restore is put in place, and what the old one said stayed in the environment.
  The names that came from the file are now forgotten before wax-player starts again, and when a restore brought another `.env`, it starts once more to read it. The real environment (the compose file, the options)
  still wins over the file.

## Changes
- `server/door.py`: the addresses under `/static/`
- `server/config.py`: `forget_env_file`; `server/backup.py`: `at_start`; `server.py`

## Verification
- `tests/test_backup.py`: the real `server.py` with a waiting restore, started again once; without the correction it runs with the old file's settings.
- `tests/test_outside.py`: the lab's addresses. Every file of `static/` but the lab's was compared with the rule: none is closed.
- All Python tests.

## Files modified
- `server/door.py`, `server/config.py`, `server/backup.py`, `server.py`, `tests/test_backup.py`, `tests/test_outside.py`, `tests/docker-update-smoke.sh` (it breaks the server on purpose, at that line)
