# Browsers come to the address outside by https only

## Intent
Somebody who types the address without `https` asks once in the open before the proxy sends them on, and whoever sits on that way could answer in its
place. **Prompts summary:** https only for browsers at the port for outside, as security proposed.

## Design
- The pages at the port for outside (sign-in, every step to and from Google, the app's page) carry `Strict-Transport-Security: max-age=15552000`: half a
  year, anew with each visit. Browsers mind it only when it came by https, so nothing changes for somebody who has no https yet.
- For this name only, not for others of the domain, and in no list of the browsers' makers: that could not be taken back.
- It holds for every port of the name. The name for outside cannot be the one used for wax-player at home (the guide says so already), and port 8780
  never sends it. Another page of the NAS that somebody opens by the same name without https stops opening in that browser: the guide now says to take a
  name used for nothing else.
- So a browser that was there cannot tell any more whether `http://<the name>:8780` answers: the guide makes that check the first one, and says what to
  use later. "Check the address" is asked by the server, and sees what it saw before.
- Answers of the API and files say nothing of it.

## Changes
- `server/door.py`: `ONLY_HTTPS`. The guide's checks and its advice on the name. `static/js/outside.js`: what "Check the address" says of a port that answers too.

## Verification
- Tests: the header at each step, and not at home nor on the API. All the Python tests pass.

## Files modified
- `server/door.py`, `static/js/outside.js`, `docs/listen-from-outside.md`, `tests/test_signin.py`
