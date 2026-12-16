# feat: an install on a Synology without SSH, and a skill that does it in DSM with you

## Intent
An official guide and a skill for the install in DSM's own pages, to be tried first on the owner's NAS. Version 0.9.1.

Prompts summary:
- "I'd like a official doc and a UI skill if possible and I want to use it for the install (dogfood)", then "Yes, go ahead" to
  the plan.

## Design
- **No user numbers.** Without `PUID`, the server runs as the user who owns the data folder: on a NAS, whoever made it in File
  Station. A folder owned by root goes to the image's own user, as before. `PUID` / `PGID` still win.
- **The log says who runs, and when the music cannot be read.** An unreadable share looked like an empty library.
- **Data apart from the project.** Synology's documentation says that deleting a project deletes its data, so the guide now has
  two folders. An existing install does not have to move.
- **Updates** by changing the version under YAML Configurations, as Synology documents it, not by updating the image.
- **The skill** `install-on-synology`: the user signs in, agrees before each creation or change, and sees every setting first. It
  never presses Clean or Delete, changes no firewall, user or permission, plays nothing. It also covers a trial beside another
  wax-player, the move from it, updates and going back. Without a browser it can control, it guides step by step.

## Changes
- `docker-entrypoint.sh`, `docker-compose.synology.yml`, `docs/install-synology.md`, `docs/nas-deployment.md`, `README.md`
- `skills/install-on-synology/SKILL.md` (new), `skills/install-wax-player/SKILL.md`, `.claude-plugin/plugin.json` (0.9.1)
- `tests/test_install_docs.py` (new): the compose file, the guide, the plan and the skills hold the same project and version.

## Verification
- `tests/docker-smoke.sh` on the image of this branch: passes, with two new checks (the owner of the data folder, an unreadable
  music folder).
- Full Python suite: 376 OK. ruff clean.
- The DSM steps come from Synology's documentation (Project, Image). **Nothing was tried in DSM yet**: the first install with the
  skill will correct the guide and the skill. The guide's web page, with pictures, comes after that.

## Files modified
- The files above, `tests/docker-smoke.sh`, `CLAUDE.md`
