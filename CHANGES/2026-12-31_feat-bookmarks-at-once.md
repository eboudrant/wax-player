# A bookmark made on one device shows on the others at once

## Intent
Prompts summary: "would be cool if when you add a bookmark on a device it shows on another device". Until now another client read them only when
somebody came to look.

## Design
- The state of what plays, which `/api/player` gives and `/api/events` sends when it changes, has one more number for an episode: `marks_turn`.
  It is another one after each change to this profile's bookmarks in that episode, made, changed or taken away, also when told later by the outbox.
- It is made of how many there are and of when they were changed, read from the database, so it holds after a restart and says nothing of the
  bookmarks. Each person's state has their own: nobody learns of another's.
- An addition to the API: a client that does not know it sees what it saw.
- Likes of the episode that plays are in that state already.

## Changes
- `podcastmarks.turn`, `Player.state`; the page reads the bookmarks again when the number is another one.

## Verification
- Tests: the number after each kind of change, for two people; the event's state changes for one and not for the other; the page shows a bookmark
  made, colored and removed elsewhere, reads once for each, and nothing without a change.
- Not tried: two real devices.

## Files modified
`server/podcastmarks.py`, `server/player.py`, `static/js/bookmarks.js`, `demo/fake-api.js`, `shared/README.md`, `shared/api.json`,
`tests/test_podcastmarks.py`, `tests/test_podcast_play.py`, `tests/screenshots/views.spec.js`
