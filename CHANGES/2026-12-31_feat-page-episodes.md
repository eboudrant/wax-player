# Episodes of podcasts in the queue and in playlists: the page

**Date:** 2026-12-31
**Type:** feat

## Intent
Prompts summary: "and add to playlist", for episodes of podcasts, songs and episodes in one queue. This is the last step of four: what people see. The picture was agreed on before.

## Design
- An episode's three dots begin with "Play next", "Add to queue" and "Add to a playlist", as a track's do.
- Its line in a playlist and in Up next: the podcast's picture, its title without the podcast's name and number, as the name stands beside it (`shared/cases/podcasts.json`, `beside`), "Night Drive · 1 h 12 left" with the bar once it is begun, and its whole length. It goes on where the listener stopped.
- An episode that cannot be played stays, gray, and is passed over: "Its podcast no longer has it" "You no longer follow its podcast" or, while they are off, "Podcasts are turned off". "Remove them" is about files that are gone only, as an episode may come back.
- A playlist says "5 tracks, 2 episodes"; its length leaves out what cannot be played.
- Why a line cannot be played is as easy to read as the other second lines, also "Its file is gone" of a track: only the title and the picture are faint now.
- A long title of an episode has up to two lines in Up next.
- "Save as a playlist" in Up next takes the episodes too. Played in this browser instead of a device that sleeps, a queue comes whole, with its episodes: `shared/cases/asleep.json` has the rule.
- Every line of a playlist stays equally high, as dragging counts on that.
- The demo's pretend server knows it all as well. Its own playlists stay music only: podcasts are off there until somebody turns them on.

## Changes
- See "Files modified". No new request and no new field of the API.

## Verification
- A page test with a playlist of both kinds, on a phone's and a computer's width: added from the menu, one of a podcast left meanwhile, played, in Up next, saved from there. Two pictures.
- `tests/demo.test.js`: episodes in the pretend server's playlists and queue, for two people.
- Not tried on a real device.

## Files modified
- `static/js/playlists.js`, `podcasts.js`, `player.js`, `asleep.js`, `album.js`, `static/styles.css`
- `demo/fake-api.js`, `shared/cases/asleep.json`, `shared/cases/podcasts.json`, `shared/README.md`, `CLAUDE.md`
- `tests/demo.test.js`, `tests/shared.test.js`, `tests/screenshots/`
