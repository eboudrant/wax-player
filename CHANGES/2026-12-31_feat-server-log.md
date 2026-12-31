# The server's log from the page

## Intent
Prompts summary: "we need a way to extract the logs from the UI", for the web page only. The owner saw a drawing and said to build it.

On a NAS the log is hard to reach, and an update of the container takes it away.

## Design
- Settings > Updates > Server log: the newest lines, and a button that saves the last 7 days as a text file. For an admin, at home only.
- What the server prints goes where it always went. A copy of each line, with its date and time, goes into a file a day in the data folder.
- Lines about requests are not kept: one comes each second, and they hold what somebody searched. Of an error on a request only the first two words of its path are kept.
- It names devices with their addresses, folders, a file or album that made trouble, and says when somebody signed in from outside, not who. The box says so.
- An error on a request is told by its kind and its place in the code, not in its own words.
- What ffmpeg says about a file that made trouble while it played goes to the log without its name now, and a client that leaves in the middle is no line.
- 2 MB a day at most, readable by the server's user alone, in no backup. When the disk takes nothing, the line is left out and the server goes on.
- **Stored data:** a new folder `log` in the data folder. An older version leaves it alone.

## Changes
- `server/serverlog.py`, new; `GET /api/log`, `GET /api/log/file`; `static/js/updates.js`.
- The Synology guide and the skill for a server that is installed say where it is.

## Verification
- `tests/test_serverlog.py`: what is kept and what is not, old days, a full day, a full disk, two threads at once, who may read it.
- A real server: a search is in what it prints, and not in the file.
- A page test, with its pictures. Not tried on a NAS.

## Files modified
- `server/serverlog.py`, `server.py`, `server/files.py`, `server/door.py`, `server/smaller.py`, `server/streamed.py`, `server/handler.py`, `server/admins.py`, `server/datafolder.py`
- `static/js/updates.js`, `static/js/settings.js`, `static/index.html`, `demo/fake-api.js`
- `docs/install-synology.md`, `skills/set-up-wax-player/SKILL.md`, `CLAUDE.md`, tests
