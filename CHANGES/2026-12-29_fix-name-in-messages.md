# fix: the last messages that still said wax-player

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: errors that people read say "Wax Player"; a test keeps it so.

## Design
- The messages of the page say the name since the pull request about it. Left were the lines in the terminal and the container's log.
- What a program reads stays: `wax-player --version`, the names of backups, the folder in the Drive, the service in the network.
- The launcher's own lines wait for the next Base: they are in the image.

## Changes
- `server.py`, `server/backup.py`: five lines
- `tests/test_name.py`: no string of the server names the program in a sentence as "wax-player"

## Verification
- The new test finds the old messages in 26.34.0 and none now

## Files modified
- `server.py`, `server/backup.py`, `skills/install-on-synology/SKILL.md`, `tools/fake_care.js`, `tools/fake_updates.js`, `tests/`
