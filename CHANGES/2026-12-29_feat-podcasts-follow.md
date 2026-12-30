# feat: podcasts that somebody follows (server only)

**Date:** 2026-12-29
**Type:** feat

## Intent
Prompts summary: paste the link of a podcast, see its episodes, know which are new and which were played. This is the second piece: reading and keeping. Playing and the page come later.

## Design
A podcast is one row for the house and is fetched once. Who follows it and what was played belong to each profile; for anybody else it is not there.
Adding has two steps: `look` fetches and says what is there, `add` takes the word that `look` gave, so what is added is what was looked at.
A feed that fails or is empty takes nothing away. An episode that leaves the feed is kept for 30 days,
so that a feed that is short for a day does not make old ones new. Feeds that a strict reader refuses (names of HTML, a single &, other encodings) are repaired once and read again. An episode's number is never used again. One that is no longer followed can come back for 30 days.
The feed is read by expat with a DTD refused, and all its texts become plain words. From outside a person reads and marks their own; what makes the server fetch is for home.

## Changes
- `server/podcastfeed.py`: a page that names a feed, and the feed
- `server/podcasts.py`: four new tables in user.db, following, episodes, new and played, an hourly look
- `server/handler.py`, `server/door.py`, `server/admins.py`: `/api/podcasts`
- `server/outward.py`: says at which address it ended after redirects

## Verification
- tests of the feed, of the store and of the requests at home and from outside, with invented podcasts. Not tried with a real one.
- 26.36.0 started on data that holds podcasts: it leaves them alone, and this code finds them unchanged. A backup holds them, as all of user.db, with the addresses of the feeds.

## Files modified
- the files above, `server.py`, `server/database.py`, `server/profiles.py`, `CLAUDE.md`, tests
