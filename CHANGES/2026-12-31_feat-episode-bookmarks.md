# Bookmarks in the episodes of podcasts

## Intent
A button that saves the place where one is in an episode; later a color and a text for it, a jump back to it, and a list of all of them.

Prompts summary: "I'd like a button, user tap it, we save the bookmark, then if user tap the bookmark it can change the color and add text."

## Design
- One tap saves, nothing opens, the sound goes on. No second one within 5 seconds of another.
- A mark's id is made by the client at the tap, so one that is sent twice, now and later, is one mark. Its episode and its place never change, only color and text, each by the later word.
- Taken away is for good, for that id: only the id is remembered, for a year, so that a line told late does not bring it back. "Undo" makes a new one.
- Each profile's own. They go 30 days after that profile stopped following the podcast, as likes do. Taking one away always works.
- The text (200 characters) is in no log, no list of episodes and no search.
- A change that waits its turn is never sent, nor shown, as the next person's; no list from before a change is shown after it.
- The flags are one Tab stop, the arrows go on from there. The place to tap of a flag never lies over the big buttons.
- 200 in an episode and 5,000 for each profile at most.

## Changes
- Server: `u.podcast_marks`, `POST /api/podcasts/bookmark`, `marks` with an episode, `bookmarks` (their number) with each episode in a list, the line `bookmark` of the outbox, `at` when an episode is played, `bookmarks` in `/api/hello`. Open from outside for one's own profile.
- Page: the button right of "30 seconds forward", a flag for each above the waveform, their number left of "30 seconds back", which opens the list at the side; a dialog with "Play from here", text, color, "Remove" with "Undo", "Save"; a small sign and the number on an episode's row.
- The demo and `shared/` have them too.

## Verification
- `tests/test_podcastmarks.py`; page tests for phone and desktop (one tap, a slow line, the keyboard); the demo's tests.
- Not tried: a real device.

## Files modified
`server/podcastmarks.py` (new), `server/podcasts.py`, `server/handler.py`, `server/door.py`, `server/outbox.py`, `server/player.py`, `server/hello.py`, `server/profiles.py`,
`static/js/bookmarks.js` (new), `static/js/podcasts.js`, `static/js/history.js`, `static/js/player.js`, `static/js/nowplaying.js`, `static/index.html`, `static/styles.css`,
`static/wax-design/tokens.css`, `demo/fake-api.js`, `shared/`, `tools/shared_files.js`, `docs/using.md`, tests.
