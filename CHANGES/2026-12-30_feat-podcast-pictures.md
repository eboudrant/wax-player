# Podcasts have their pictures

## Intent
The fifth step to podcasts on the server: a podcast's picture, before the page shows any. The page shows nothing of podcasts yet.

Prompts summary: podcasts, one step after the other, each a small change. With an invented podcast only.

## Design
- The server fetches the picture, once, and serves it as it serves covers: `/art/<hash>-<size>.jpg`. Neither the page nor a device asks the publisher.
- It goes out by the one way for addresses that a feed names (`server/outward.py`), with its limits. What comes back is a picture by its first bytes (JPEG, PNG,
  WebP), whatever the publisher calls it, of 25 million pixels at most. Only the sizes made from it are kept.
- Nothing is fetched because somebody looks at a page. The thread that looks for new episodes does it, for podcasts that somebody follows, and the
  look at a link waits three seconds for its picture.
- One that cannot be had is asked for again a day later, one that is here after 30 days. A picture that is here stays when the new one
  cannot be had, also when the feed names another address for it.
- A table in `library.db` says which picture belongs to which address, as a hash of it: an address can hold somebody's key. All of it can be fetched again.
  Addresses that no podcast names any more are forgotten. When it cannot be written (a full disk), the publisher is still asked once a day only.

## Changes
- `art_hash` in what a look finds, in the list of podcasts and in a podcast; `latest` in both, when its newest episode came out.
- An episode that plays has the picture, also on the device, and the cover's colour.
- Pictures have places of their own among what the server fetches: a slow one takes no feed's place.
- Chosen offline while the server runs, it looks for no episodes and no pictures any more.
- After a seek, the wait before a slow device is sent to its place again always begins anew.
- A test of the kept place looked at the player a moment too early now and then.

## Verification
- `python3 tools/run_tests.py podcast`: a pretend internet, pictures made by ffmpeg.
- Not tried with a real podcast, nor with a real device.

## Files modified
- `server/podcastpictures.py` (new), `server/podcasts.py`, `server/player.py`, `server/covercolors.py`, `server/covers.py`, `server/outward.py`, `server/database.py`, `CLAUDE.md`
- `tests/test_podcast_pictures.py` (new), `tests/test_podcast_play.py`
