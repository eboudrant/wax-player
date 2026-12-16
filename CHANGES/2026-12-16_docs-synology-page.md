# docs: the Synology guide as a web page, with a form that writes the project's file

## Intent
The official install guide, with pictures from the first real install, and the skill in its final shape.

Prompts summary:
- "I'd like a official doc and a UI skill if possible and I want to use it for the install (dogfood)", "now the doc / skill".

## Design
- **One text**: `docs/install-synology.md`, read on GitHub and built into https://eboudrant.github.io/wax-player/install/ by a small
  converter (standard library, only the Markdown the guide uses). A missing link or picture stops the build.
- **A form** replaces the example on the page: the music folder, the data folder and the time zone (the browser's) give a
  `docker-compose.yml` to download or copy. It starts from the guide's own example, so version and settings are the guide's.
  Nothing typed leaves the page.
- **Upload first**: DSM takes a file as well as a text, which avoids its editor's surprises (added spaces, a text saved one
  change late). The editor stays as the other way.
- **Pictures** from DSM 7.2.2: the permission, the Create Project window, the project's page. No names or addresses: the user
  name was replaced, and the fields of the Create Project window were filled in for the picture.
- **The skill**: its general rules are back in their place, and it uploads the file when the agent can.

## Changes
- `demo/guide.py`, `demo/install.html`, `demo/install.css`, `demo/install.js` (new), `demo/build.py`, `docs/synology/` (new)
- `docs/install-synology.md`, `skills/install-on-synology/SKILL.md`, `README.md`, `CLAUDE.md`
- `.github/workflows/pages.yml` (the guide's files publish the site too), `.github/workflows/ci.yml` (the form's test)

## Verification
- `tests/install-page.test.js` (4): the file equals the guide's, settings in place, quoting, errors. `tests/test_demo_build.py`:
  every link and picture of the page exists, no Markdown left over.
- `docker compose config` accepts a generated file with spaces in a folder's name.
- The page looked at in a browser, at a computer's and a phone's width.
- Uploading the file in DSM was not tried: the install used the editor.

## Files modified
- The files above, `tests/install-page.test.js`, `tests/test_demo_build.py`
