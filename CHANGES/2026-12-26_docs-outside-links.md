# The guide for listening from outside is linked

## Intent
Settings > Outside is there for every admin now, and nothing led to its guide. **Prompts summary:** a link on that page and one in the README, before the release.

## Design
- The page says "Read the guide first", under its first lines, before a PIN or a switch.
- The README keeps Tailscale or a VPN first for who listens alone, then the second port with how far it was tried. That port 8780 has no login stays the first sentence.
- The guides for an installation go on speaking of home only.

## Changes
- `static/index.html`, `README.md`, `CLAUDE.md`.

## Verification
- `tests/test_outside_guide.py`: both links are there, and nothing else published leads there. Page tests with new pictures.

## Files modified
- `static/index.html`, `README.md`, `CLAUDE.md`, `tests/test_outside_guide.py`, `tests/screenshots/`
