# feat: albums link to Discogs, and Discogs covers in Change cover

## Intent
A quick way from an album to its page on Discogs, and one more place to look for a cover.

Prompts summary:
- "for album could we have link to discogs and also propose discogs as a source for cover"
- The design plan first; then "Yes, build it"

## Design
- MusicBrainz already gave the Discogs link of about half the albums; it was the last line of "About this album". It is
  now a chip after the year, format and genre, on the album page and in the drawer's Album tab. The Now Playing details,
  which have no chips, keep it with the other links, also when MusicBrainz knows nothing of the album.
- The Discogs API answers nothing without an account (401 for masters, releases and search alike), so the owner pastes
  a personal access token in Settings > Discogs. It is checked with Discogs, kept in `data/discogs.json` (0600), sent to
  `api.discogs.com` only (not to the image host, not along a redirect), never to the page, never in a backup, and can
  only be changed from the LAN. Without a token: the links from MusicBrainz, nothing else, and the picker does not
  mention Discogs.
- Albums without a link are searched by artist and title, as strictly as on MusicBrainz (title 0.8, artist 0.6; a
  compilation only matches Various Artists or the artist its folder names), the master first, then a release. The result
  is kept apart from the album info (`u.album_discogs`), a miss for 30 days. MusicBrainz's link always wins.
- The search has a thread of its own, so it never holds up the album info of new music. Discogs allows 60 requests a
  minute per address, shared with any other app on the machine: the search stays at 30 and waits when Discogs says little
  is left; the cover picker goes first. Three failures in a row, or a refused token, stop the pass: the albums left wait
  for the next one.
- Covers, last in the picker: the images of the album's page (the front first) and the front of each pressing with its
  year, country and format. The list of pressings only has small images: the full one is asked for when the owner picks it.
  Without a link, or with typed words: a search. Never used to pick a cover automatically.

## Changes
- `server/discogs.py` (new): token, rate limit, matching, links, background search, covers.
- `server/covers.py`: the `discogs` source, `i.discogs.com` as an image host, pressings resolved when chosen.
- `server/database.py`, `server/userdata.py`: `u.album_discogs`, `discogs_url` and `discogs_covers` on an album, the link
  follows a renamed album.
- `server/handler.py`: `GET /api/discogs`, `POST /api/discogs/token` and `/forget`; Refresh info searches Discogs too.
- `static/js/discogs.js` (new): Settings > Discogs, the chip. `album.js`, `covers.js`, `nowplaying.js`, `settings.js`.
- Demo: real Discogs links in the catalog (from MusicBrainz, `tools/build_demo_catalog.py`), no token.
- README "Discogs", install guide, CLAUDE.md, PLAN.

## Verification
- `tests/test_discogs.py` (19) against a pretend Discogs on localhost: the token checked, 0600, never in the page's state
  or a backup, not sent along a redirect, refused later; strict matching; which albums are searched; failures; covers of a
  master, its pressings and a search; the rate limit; the routes, refused through the tunnel.
- Screenshot tests: the chip, the Discogs covers and the message when it refuses, no Discogs section without a token,
  Settings without and with a token.
- `mobile/now-playing-meters.png` taken again: the one from PR 107 had caught the needles before they settled, and failed
  on `main` too. Three runs here and the pictures of two failed CI runs agree on the new one.
- A test copy of the owner's library on another port, with no device.
- Full suite, ruff, bandit, node tests.

## Files modified
- `server/discogs.py`, `server/covers.py`, `server/database.py`, `server/userdata.py`, `server/metadata.py`,
  `server/handler.py`, `server.py`
- `static/js/discogs.js`, `static/js/album.js`, `static/js/covers.js`, `static/js/nowplaying.js`,
  `static/js/settings.js`, `static/index.html`, `static/styles.css`
- `demo/catalog.js`, `demo/demo-data.js`, `demo/fake-data.js`, `demo/fake-api.js`, `tools/build_demo_catalog.py`
- `tests/test_discogs.py`, `tests/demo.test.js`, `tests/screenshots/`
- `README.md`, `skills/install-wax-player/SKILL.md`, `CLAUDE.md`, `docs/PLAN.md`
