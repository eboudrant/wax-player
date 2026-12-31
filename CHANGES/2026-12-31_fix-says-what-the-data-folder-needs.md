# The server says what its data folder needs

**Date:** 2026-12-31
**Type:** fix

## Intent
Prompts summary: on a NAS where the server may not write in its data folder, the container stopped with a traceback and started again without end. The owner asked for a plain message and for the step that the guide did not have.

## Design
- The server looks at its data folder before anything else, by writing a small file there and taking it away again. When it may not: one message with the folder, the user it runs as and what to press on a Synology. It then waits, looks again every 30 seconds, and starts by itself.
- It changes no permission by itself.
- The owner's database and `.env` are looked at in the same way. A library database that may only be read is said, and the server starts as before. Another folder in it that is shut (covers, queues, meters) is said, and the server starts.
- A full disk: with data there it starts as before, and says it. Without, or when the databases do not open, it waits for room.
- It is in the server and not in the image, so it comes with an update too.

## Changes
- `server/datafolder.py`, new; `server.py` asks it; `server/config.py` takes the folder's place from it.
- The Synology guide asks for the user's own Read/Write on the shared folder with the data, as it did for the music. The two install skills too.

## Verification
- `tests/test_datafolder.py`: a folder that may not be written in (also with the real server), a database, a folder inside, a full disk, another fault, and a folder that is all right: nothing is said, nothing is left there.
- By hand on a small disk that was really full, with data and without: it waited, and started when there was room.
- Not tried on a NAS.

## Files modified
- `server/datafolder.py`, `server.py`, `server/config.py`, `tests/test_datafolder.py`
- `docs/install-synology.md`, `skills/install-on-synology/SKILL.md`, `skills/install-wax-player/SKILL.md`, `CLAUDE.md`
