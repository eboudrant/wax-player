# The next track after a failed fetch, and AIFF in the browser

## Intent
**Prompts summary:** correct the small faults found by reading the page's code: music in the browser that stays silent without a word.

## Design
- **The next track** is fetched in the last 30 seconds of the present one. When that failed (the server was away for a moment, or the browser does not play the file), nobody looked at the fault, and at its turn
  the track stayed at 0:00 for ever. Now it is fetched again when its turn comes. If it fails then too, it is the current track, and what is there for that acts: wait for the server, or say it and skip.
- **AIFF** in the browsers that do not play it themselves is read by the page (`pcm-player.js`):
  - Another file picked, or Pause pressed, while a file is still loading: only the last word counts, from another screen too. Before, it stayed silent, or played after the Pause.
  - A file that holds less sound than its header says ends where its sound ends.
  - A seek to the very end is the end of the track. Before, it was called a track that could not be played.

## Changes
- `static/js/browser-player.js`: `swap`, `apply`; `static/js/pcm-player.js`

## Verification
- `tests/browser-player.test.js`; `tests/pcm-player.test.js`, new: the real player on a pretend AudioContext. Each new test but the first, plain playing, fails on the code before.
- Not tried by ear.

## Files modified
- `static/js/browser-player.js`, `static/js/pcm-player.js`, `tests/browser-player.test.js`, `tests/pcm-player.test.js`
