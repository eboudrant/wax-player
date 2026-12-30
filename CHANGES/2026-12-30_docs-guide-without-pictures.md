# The Synology guide without its pictures

## Intent
Pictures of another program's pages grow old with its next version. The written steps say everything.

Prompts summary: take the pictures out of the guide; other words for the Blue glow meters.

## Design
- The three pictures leave the guide and its web page. The steps stay word for word.
- `demo/guide.py` no longer knows pictures: the guide has none.
- Blue glow looks as before; only two comments say it in fewer words.

## Changes
- `docs/install-synology.md`, `docs/synology/` removed, the web page's build and style.
- Comments in `static/js/nowplaying.js` and `static/wax-design/themes/blue-glow.css`.

## Verification
- `python3 tools/run_tests.py demo_build install_docs`; the site built, the guide's page has no picture and no link to one.

## Files modified
- `docs/install-synology.md`, `docs/synology/` (removed), `demo/guide.py`, `demo/build.py`, `demo/install.css`, `static/js/nowplaying.js`,
  `static/wax-design/themes/blue-glow.css`, `.github/workflows/pages.yml`, `tests/test_demo_build.py`
