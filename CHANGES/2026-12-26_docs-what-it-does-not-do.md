# What wax-player does not do, and where to ask

## Intent
Somebody new should know before the install whether wax-player is for them, and where to go when it does not work.
**Prompts summary:** say in the README what it does not do, promise no more than was tried, say which systems nobody has tried, add forms for issues, and correct the demo's description.

## Design
- Each statement was checked in the code: the formats are those of `AUDIO_EXTENSIONS`, there are no playlists, and wax-player makes no groups of players. A group made in the Sonos app is one player (`server/sonos.py`), never tried on real speakers, and the README says so.
- "Does it work with my player?" now says "it should", with the two models that were tried. "Most do", of the next track without a gap, had nothing behind it either.
- Three short forms instead of blank issues, as each asks people to leave out names and addresses. A player that is found has its own test and report, so that form sends people there first.
- The demo's albums stay as they are; only its description was wrong.

## Changes
- README: "What it does not do" and "Help"; the player question; what was tried beside the installs.
- The guide's part for other NAS, and the install skill for Windows.
- `.github/ISSUE_TEMPLATE/`, the description in `demo/index.html`.

## Verification
- The Python and demo tests, the demo and the guide's page built, the forms read against GitHub's rules for them.

## Files modified
`README.md`, `docs/install-synology.md`, `skills/install-wax-player/SKILL.md`, `demo/index.html`, `.github/ISSUE_TEMPLATE/`
