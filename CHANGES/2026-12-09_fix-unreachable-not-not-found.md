# fix: an album that cannot be loaded says why (not found, a server error, the server not reachable)

## Intent
A new album (Tame Impala, Deadbeat) showed 2 tracks and "Album not found" on a click. The server had stopped (the
Claude app stops the one it runs on this Mac): the page kept its last list, from early in the copy, and any failed
request read "Album not found".

Prompts summary:
- "I just added a new disc, tame impala, I only see 2 tracks and when I click on it it says album not found"

## Design
- Looked at first: the library had the whole album (12 tracks, its copy over, the same id all along), and the server
  answered its page. A slow copy replayed against a server of its own (three tracks written over 50 s) showed the album
  arrive (2 tracks, then 3, then complete) with every request for its page answered: nothing wrong there.
- `apiGet` keeps the answer's status on its error; `failureText` tells the three apart: 404 "Album not found", another
  status "wax-player had a problem (500): try again", no answer "wax-player cannot be reached: is the server running?".

- CI: the Python job runs on `ubuntu-24.04`: the `ubuntu-latest` image moved to 26.04, whose apt lists only Microsoft's
  repository, so ffmpeg could not be installed and every Python job failed before its tests.

## Changes
- `static/js/api.js`: `e.status`, `failureText`. `static/js/album.js`: the album page uses it.
- `tests/screenshots/views.spec.js`: the three cases.
- `.github/workflows/ci.yml`: the Python job on `ubuntu-24.04`.

## Verification
- Screenshot test: a 404, a 500 and a refused connection each give their message.

## Files modified
- `.github/workflows/ci.yml`, `static/js/api.js`, `static/js/album.js`, `tests/screenshots/views.spec.js`, `CHANGES/2026-12-09_fix-unreachable-not-not-found.md`
