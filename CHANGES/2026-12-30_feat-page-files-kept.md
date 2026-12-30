# feat: the page opens quicker the next time

**Date:** 2026-12-30
**Type:** feat

## Intent
Prompts summary: look at the speed of the server and the page, the heaviest first, measured on the old code before anything is changed.

## Design
- The browser asked about each of the page's 65 own scripts and styles at every visit, only to hear that nothing had changed.
- The address of each file now says what is in it (`/static/js/player.js?v=<of its content>`), and the browser keeps such a file for a year without
  asking. The page itself is still asked for at every visit: a file that changed has another address in it, so a new version is seen at once.
- By its content and not by the version's number: a checkout has no number, and what is the same in the next version is not fetched again.
- A file asked for without that, or with an older one, is asked about each time, as before: after an update an open page never keeps a wrong file.
- A release makes the page once, as it starts, so that nobody waits at a visit for a look at 65 files on a disk that slept. A checkout looks
  each time.
- Each file is read once for an answer: its name, whether it is kept and what is sent are of the same bytes, also when it changes in that moment.
- From outside such a file is kept by that person's browser only, as the others.

## Changes
- `server/pagefiles.py` (new): what is in a file, and the page with its addresses
- `server.py`: a release makes its page at the start
- `server/handler.py`, `server/door.py`: the page and its files are sent that way

## Verification
- Old and new in turns, five times each, 100 invented albums, a pretended line of 20 Mbit and 100 ms. Until the albums are there, in the middle:
  first visit 1.70 s and 1.71 s, the next visits 1.44 s and 0.30 s
- `tests/test_requests.py`: a changed file has another address, an older address is not kept, nor a file that changes while it is sent; `tests/test_outside.py`

## Files modified
- `server/pagefiles.py`, `server/handler.py`, `server/door.py`, `server.py`, `tests/test_requests.py`, `tests/test_outside.py`
