# Faults of the page found by reading all of it

**Date:** 2026-12-31
**Type:** fix

## Intent
Prompts summary: a review of the whole code of the server and the page, first only read, then the real faults corrected with a failing test each where it can be done. This is the page's part.

## Design
Nothing looks different. Most faults are of three kinds: an answer that comes when something else is on the page, a request that never answers, and a second press that falls on what the first one changed.

## Changes
Playing:
- AIFF in this browser: after a stalled line the late sound comes one piece after the other, not all at once, and the clock waits with it.
- A jump just before the next track is no jump in that one (`server/browser.py`), nor is a finger that lets go of the seek bar after the track changed.
- A track that breaks off goes on, also when the question whether the server is there is never answered.
- Two quick taps on Repeat or Shuffle are two steps, whatever answer comes between them.
- The Up next list is the chosen device's, also when the answer of the one before comes late.
- The lock screen has its title again when the music comes back to this browser.
- Space held down on Now Playing is one press. An idle device leaves no track marked as playing.

Library and settings:
- A double click on a playlist line's x takes one track out.
- A tag that could not be saved is in its field again, and a request without an answer holds up the others for 20 seconds at most. What is typed there stays when the album is drawn anew.
- Search results do not come onto another tab, the Tracks tab does not wait for ever, a late failure does not cover the statistics.
- The report of a device takes the firmware as it is typed.
- "Back up now" comes back after a backup that was running; "Edit set" tapped twice keeps what is typed.

## Verification
- Tests that fail before and pass now: `tests/player-bar.test.js` (new), `tests/pcm-player.test.js`, `tests/browser-player.test.js`, `tests/test_browser.py`, and the page tests named "review:".
- Not tried: a real phone's lock screen, a real slow line.

## Files modified
- `static/js/`: `album.js`, `albumsets.js`, `backup.js`, `browse.js`, `browser-player.js`, `devicetest.js`, `history.js`, `nowplaying.js`, `pcm-player.js`, `player.js`, `playlists.js`, `search.js`, `stats.js`
- `server/browser.py`
- `tests/`
