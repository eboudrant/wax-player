# Shorter titles for episodes

## Intent
Many podcasts begin each title with their own name. On a phone six episodes in a row then read the same, as only the end differs. What nearly all titles of
a podcast begin with is now left out where a title is shown.

Prompts summary: a podcast whose titles all look the same on a phone; yes to shorter titles, after a picture.

## Design
- The server says both (`short_title` beside `title`), so every client shows the same. The publisher's title is kept as it came, nothing new is stored.
- "A : A - b" becomes "A - b". Then a beginning that 8 of 10 titles share is left out, in a podcast of 5 episodes or more.
- It is cut only at a sign (`:`, `-`, `|`) or between the podcast's name and a number. Not after a word like "The" or "How to" that many titles share by chance.
- After such a sign the first words of the podcast's name go too, when nearly all titles have them: "Otto Brandt : Night Drive May" in "Night Drive with Otto
  Brandt" becomes "May".
- Never nothing or only a number: "Night Drive 207" stays as it is.
- On its own page the podcast's name stands above. In "Go on", the player and the queue it stands beside the title. The details of an episode show the whole title.

## Changes
- Podcasts: shorter titles in the list of episodes, in "Go on", in the player and in the queue. "Go on" also says which podcast it is.

## Verification
- `python3 tools/run_tests.py podcasttitles podcasts`, invented titles.
- A page test with an invented podcast whose titles begin with its name; looked at on a phone's and a desktop's size.
- Not tried with a real podcast.

## Files modified
- `server/podcasttitles.py` (new), `server/podcasts.py`
- `static/js/podcasts.js`, `player.js`, `nowplaying.js`, `browser-player.js`
- `demo/fake-api.js`, `demo/fake-data.js`, `shared/`, `CLAUDE.md`
- `tests/test_podcasttitles.py` (new), `tests/test_podcasts.py`, `tests/screenshots/views.spec.js`
