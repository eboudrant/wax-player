# The waveform of an episode grows while its file comes

## Intent
Prompts summary: the owner asked whether the waveform could be built while the episode loads, as it "would be cool effect in ui".

## Design
- As before, the server fetches the whole file once an episode has played for half a minute, at half a megabyte a second. New: ffmpeg reads the same
  bytes as they come. Nothing more is fetched, and the levels for the meters are still read from the whole file.
- MP3 and AAC only, and only when the publisher says the size before. For the others, and for one made ahead of time, it comes in one go, as before.
- What is kept is of a whole file of the right size only, all of it handed to ffmpeg: else the whole file is measured as before, and also
  for one of less than ten minutes, where the half second counts that a file seems longer while it comes. The part so far is
  in memory, and goes when the fetch breaks off. It is for the profile that plays the episode, at home, not in private listening.
- ffmpeg gets no name and no address for it: we hand it the bytes, and it may read nothing else.
- `waveform_part` on the track that plays is another number each time there is more, 40 times at most, so with `/api/events` nobody asks on a timer.
  `/api/tracks/<number>/waveform?part=1` gives the part, with `until`. A client that does not know them sees what it saw.
- What is to come is a flat line, a part rises in 0.3 seconds, and the last step, when the loudest place is known,
  is soft as well. Nothing changes under a finger. The plain line of an episode
  lies at the foot of the bars from the start, so neither it nor the bookmarks step. With reduced motion nothing moves.

## Changes
- `server/episodewave.py`: `_Meanwhile`, `coming`, `part`; `server/waveform.py`: the least that the loudest place counts as.
- `static/js/waveform.js`: a part, and bars that rise.

## Verification
- `tests/test_episodewave.py`: the part while the publisher holds back the rest, MP3 and AAC; it goes when that breaks off or is stopped, and when
  another file plays; only for whom it is made; whatever goes wrong with it, also a failing disk, the whole file is measured as before.
- A page test: flat, growing, held by a finger, whole, another file, dropped, and with reduced motion.
- Not tried: a real publisher, a NAS.

## Files modified
`server/episodewave.py`, `server/waveform.py`, `server/handler.py`, `server/player.py`, `static/js/waveform.js`, `static/styles.css`, `demo/fake-api.js`, `shared/api.json`,
`shared/README.md`, `docs/using.md`, `CLAUDE.md`, `tests/test_episodewave.py`, `tests/screenshots/views.spec.js`
