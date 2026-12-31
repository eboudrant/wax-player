# An episode that does not come is no lost connection

**Date:** 2026-12-31
**Type:** fix

## Intent
Prompts summary: found while reading. When the site of a podcast stops answering in the middle of an episode that plays in the browser, the page said that the connection to Wax Player was lost, and waited. Wax Player was there all the time.

## Design
- The server answers 502 for such an episode, and so does a proxy whose server is away. The page now asks the server itself (`/api/hello`) which of the two it is, also when an episode does not come at all.
- The server is there: the episode is asked for once more at once, from the same place, then passed over with "This track could not be played: skipped". It does not blame the file's format; nor for a file that is gone (404).
- It does not answer: as before, said once, and the music goes on when it is back. A track of the library that takes long still waits, too.
- While the music is paused or stopped, a file that breaks off does nothing: before, the page went on to the next track by itself, for any file. Play tries it again from its place.
- What changes besides: without internet at home, episodes are now passed over one after the other (five at most, then music is looked for) where the page waited before.
- Not corrected: when too many episodes are fetched at once (503) the page still speaks of the connection. It waits, which is right.

## Verification
- `tests/browser-player.test.js`: eight new tests: the publisher fails, is silent, has no such file any more; a proxy; Pause before and during the question; another track meanwhile. In the older one behind a proxy, the pretend proxy now answers for the whole server and not for the file alone.
- Not tried with a real podcast.

## Files modified
- `static/js/browser-player.js`, `tests/browser-player.test.js`
