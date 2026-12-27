# The music of a browser goes on when the server starts again

## Intent
An update starts the server again, and the music that played in a browser was cut: the server kept the queue, but told the page that nothing plays.
**Prompts summary:** should the music go on when the server restarts? Yes, for after a restart.

## Design
A browser plays by itself and tells the server about once a second what it plays. After a start the server has its queue again, with the same numbers. Now it takes the page by its
word, and the music goes on as it is, with the queue, the next track and the same listen in the history.

- Only while the server has told this browser nothing since. A command counts more.
- Only for a place in the queue of this very browser, at the very address that the server gave for it.
- The page says back two numbers of the last answer (`load`, `seek`): with others it would load the track again, or jump. **These are new in what a page or a client reports.** One that does
  not say them is told what it was told before: that nothing plays. No answer has a new field, and nothing new is stored.
- Paused stays paused, at its place. The next track that began while the server was away is the one that plays, and the one after it is in the first answer already, so the joint has
  no gap.
- **Nobody expects music the next morning.** A page that has gone quiet, waiting for the server or at the end of its track, sounds again only when the server was away for less than ten
  minutes. That is known by this browser's own listen that the start cut off, and by when its queue was last saved. When the hour of the sleep timer passed meanwhile, the music is paused, also when the server starts a
  second time before the page is back.
- **The end of the music stays the end.** A page says for hours that its track is over. The next one starts only when the start cut off the listen of that very track, so not after the
  sleep timer, nor after the end of the queue, nor in incognito, where nothing is written down. A listen knows a browser by its name only: two of one name
  with the same track last can be taken for each other, so the queue of this one must have been saved lately too.
- The tab that plays has the place, and its own volume, also when a silent tab of the same browser came first.
- The same rule holds for a browser that the server had forgotten after an hour of silence.

A network player plays on by itself, as before. The page that is open during the first update to this version is still the old one: that one time the music stops.

## Changes
- `server/player.py`: `goes_on`; `server/browser.py`: `untouched`, `take_word`, `counters`; `server/handler.py`: a sync asks for it, choosing this browser does not.
- `server/history.py`: `cut_at`; `server/sleeptimer.py`: `missed`.
- `static/js/browser-player.js`: the two numbers in the report. `static/js/player.js`: while music plays here, the page asks each second how it stands, also just after a restart.
- `shared/cases/play-here.json`: two cases of a server that started again.

## Verification
- A real server that stops and starts three times (away for 2, 6 and 6 s) under a Chromium without a window, muted, with invented music: no gap, no jump, also when it was away over
  the joint of two tracks; the queue and Pause follow.
- 35 tests: in the middle of a track, at the joint, a place far from the saved one, paused, the track over, the queue changed or gone, one queue for all on another device, two browsers, tabs,
  after an hour, foreign or made-up addresses, numbers that are none, another person, the sleep timer, the end of the queue, long away, a command that is quicker, a sync and the poll at the same time.
- All the Python and JavaScript tests.
- Not tried: Safari, a real phone, a real update by the launcher.

## Files modified
- `server/browser.py`, `server/handler.py`, `server/history.py`, `server/player.py`, `server/sleeptimer.py`, `static/js/browser-player.js`, `static/js/player.js`
- `shared/cases/play-here.json`, `tests/test_goes_on.py`, `tests/play-here.test.js`
