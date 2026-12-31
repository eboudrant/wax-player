# VU meters for the episodes of podcasts

## Intent
Prompts summary: "no vu meter on podcast?". Now Playing showed the cover only while an episode played.

## Design
- The levels come from the file that the server fetches for the waveform anyway: no other download. The waveform is kept first, then ffmpeg reads the file once more, 20 levels a second for each channel.
- Until they are there their place is kept free, and nothing moves when they come. Big meters, if chosen, then take the cover's place. Never while a finger or the mouse is down, nor while the episode's notes are open in its place.
- Beside the big meters the title of an episode has three lines, as its end tells one from another; a longer one has one line and slides.
- An episode that has a waveform but no levels is fetched once more at its next play at home, under the same rules.
- No levels for an episode of more than six hours. What the file itself is to blame for is not tried again.
- From outside only for who follows the podcast, as the waveform.

## Changes
- `server/episodewave.py`: the second run, when it is tried again, and what a page is told (`words`).
- `server/episodelevels.py`: how they are kept, 50 MB at most, those not used for the longest go first.
- `server/meters.py`: reads ffmpeg's words as they come; a level that is no number counts as silence.
- The API, additions only: `meters` and `meters_coming` of an episode that plays, and `/api/tracks/<number>/meters` for it.
- `static/js/np-layout.js` (`episode`), `static/js/nowplaying.js`.

## Verification
- `tests/test_episodewave.py`: both channels, a waveform that outlives what goes wrong with the levels, a stop and an end at each moment, files that are broken or say too much, who may ask, the room they take.
- `tests/np-layout.test.js`, and page tests with the cover and with big meters chosen: nothing moves.
- An invented episode of 2 h 40: 7 s for the waveform and 23 s for the levels on a Mac.

## Files modified
- `server/`: `episodelevels.py` (new), `episodewave.py`, `meters.py`, `player.py`, `podcasts.py`, `handler.py`
- `static/`: `index.html`, `styles.css`, `js/np-layout.js`, `js/nowplaying.js`
- `shared/README.md`, `shared/api.json`, `demo/fake-api.js`, `docs/configuration.md`, `CLAUDE.md`, tests
