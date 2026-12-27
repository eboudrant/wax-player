# Texts that say what wax-player does today

## Intent
Some texts were older than the code. A person who installs wax-player for the first time should not be told what is no longer true.
**Prompts summary:** every agent reviews its part for what is out of date; for the texts: no longer true, said twice, or missing for a newcomer.

## Design
- Only texts. What the server does was read in the code first.
- Port 8780 has no sign-in: no text sends a proxy or a tunnel there any more.
- The design notes in `docs/` keep their old version numbers: they tell how things were decided.

## Changes
- `README.md`: Wax Everywhere in the list of what it does; where to see which files were left out; `OUTSIDE` and `OUTSIDE_PORT`; what `METADATA_ONLINE=0` and
  `--offline` really stop; four files of the data folder that no backup has; the backup before a new version is
  made in Docker only; one repeat less.
- `skills/install-wax-player/SKILL.md`: listening away from home as it is now; no version numbers from before the first public release; missing albums.
- `docs/install-synology.md`: a line for missing albums.
- `docs/PLAN.md`, `CLAUDE.md`: port 8782 for outside, and the page's new name.

## Verification
- The tests of the guides and the install page.

## Files modified
- `README.md`, `CLAUDE.md`, `docs/PLAN.md`, `docs/install-synology.md`, `skills/install-wax-player/SKILL.md`
