# A README for people, and the technical parts in guides

## Intent
**Prompts summary:** the owner wants a README that is friendly to read, with the technical parts in files of the repository that people can read too, skills for AI agents that
set up the server, and a social banner. People should understand that this is self-hosted, for your own music, that the server has a web client, and that apps for iOS and
Android are coming soon.

## Design
- The README says what it is, what you need, how to install it and where to read more. No tables of variables, no commands.
- Whoever runs a server already can ask for early access to the apps, by a form of the owner's.
- Every technical part has moved to a guide in `docs/`, nearly word for word. `docs/README.md` lists them: for everybody, for the curious, and the project's own notes.
- The README keeps the headings "Away from home" and "Help", and the words "Backups to Google Drive": other pages and older versions lead there.
- A third skill, for a server that is installed already. It leads to the guides, and leaves secrets and the switch for outside to the user.

## Changes
- `README.md`, written again.
- New: `docs/README.md`, `install.md`, `players.md`, `using.md`, `updates-and-backups.md`, `configuration.md`, `ai-agents.md`, `development.md`, `credits.md`.
- New: `skills/set-up-wax-player/SKILL.md`.
- New: `docs/social/banner.png`, 1280x640, and the page it is made from. Its albums are invented. It is uploaded by hand, in the repository's settings.

## Verification
- `ruff`, all the tests, the demo site built, the plugin's files validated.
- Every link between the files leads to a file and a heading that exist.
- The new skill was tried once by another agent on a pretend server, from the source, and corrected after it.
- Not tried: the new skill with Docker, on a Synology or with a real player.

## Files modified
- the files above, `docs/install-synology.md`, `skills/install-wax-player/SKILL.md`, `.claude-plugin/`, `CLAUDE.md`, `tests/test_install_docs.py`
