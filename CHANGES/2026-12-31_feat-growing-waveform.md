# The waveform of an episode grows while its file comes

## Intent
Prompts summary: the owner asked whether the waveform could be built while the episode loads, as it "would be cool effect in ui".

## Design
- As before, the server fetches the whole file once an episode has played for half a minute, at half a megabyte a second. New: ffmpeg reads the same
  bytes as they come. Nothing more is fetched, and the levels for the meters are still read from the whole file.
- MP3 and AAC only. The others may have what is needed at their end: their waveform comes in one go, as before.
- What is kept is of a whole file of the right size only. The part so far is in memory, and goes when the fetch breaks off.
- ffmpeg gets no name and no address for it: we hand it the bytes, and it may read nothing else.
- `waveform_coming` on the track that plays, and `/api/tracks/<number>/waveform?part=1` with `until`. A client that does not know them sees what it saw.
- The page asks every two seconds. What is to come is a flat line, a part rises in 0.3 seconds, and the last step, when the loudest place is known,
  is soft as well. With reduced motion nothing moves.

## Changes
- `server/episodewave.py`: `_Meanwhile`, `coming`, `part`; `server/waveform.py`: the least that the loudest place counts as.
- `static/js/waveform.js`: a part, and bars that rise.

## Verification
- `tests/test_episodewave.py`: the part while the publisher holds back the rest, MP3 and AAC; it goes when that breaks off or is stopped; only for who
  follows the podcast from outside; whatever goes wrong with it, the whole file is read as before.
- A page test: flat, growing, whole, dropped.
- Not tried: a real publisher, a NAS.

## Files modified
`server/episodewave.py`, `server/waveform.py`, `server/handler.py`, `server/player.py`, `static/js/waveform.js`, `demo/fake-api.js`, `shared/api.json`,
`shared/README.md`, `docs/using.md`, `CLAUDE.md`, `tests/test_episodewave.py`, `tests/screenshots/views.spec.js`
