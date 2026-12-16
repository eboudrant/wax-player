# fix: stop when asked, and what the first update on a Synology taught the skill

## Intent
The first update on the NAS (0.9.1 to 0.9.2) with the `install-on-synology` skill.

Prompts summary:
- "Yes, update it", "I'm signed in".

## Design
- **The server stops at once when asked** (SIGTERM). As the first process of its container it ignored that signal, and was
  killed after 10 seconds.
- **DSM's editor can save a project's file one change late**: it saved an empty file after a paste, and `0.9.` after `0.9.2` was
  typed. Seen with an agent's input; whether it happens to a person typing is not known. The skill adds a harmless change at
  the end, and reads back what was saved before it starts anything.
- The guide says what to do when the version was saved wrong.

## Changes
- `server.py`, `tests/docker-smoke.sh` (a stop takes less than 8 s)
- `skills/install-on-synology/SKILL.md`, `docs/install-synology.md`

## Verification
- The update on the NAS ended well with these steps: 0.9.2 runs, all albums are there, a backup was made before the new version
  opened the data, and the players of the house are found.
- `tests/docker-smoke.sh` passes on this branch's image. On the published 0.9.2 it fails: "the stop took 10 s".

## Files modified
- The files above
