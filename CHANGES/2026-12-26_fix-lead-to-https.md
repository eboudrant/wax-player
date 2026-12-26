# The address for outside leads on to https

## Intent
Opened with http instead of https, the address for outside showed the sign-in page as it was. Most browsers go on with https by themselves; in one that does not, the sign-in would have failed at its end, as its cookies are for https only.
**Prompts summary:** opened by http it loads; yes, lead from http to https.

## Design
- The first page sends everybody without a sign-in to the full address of the sign-in page, https included, and the button there leads to the full address too.
- Nothing is read from what a proxy says about http or https. Behind two proxies that is often wrong, and a server that trusts it can send a browser round in circles.
- Somebody who is signed in already and comes by http goes straight on to the music.
- Who may come in, and how, is the same as before.

## Changes
- Three addresses in `server/door.py`, one in `static/sign-in.html`.

## Verification
- A test of the addresses; the tests of the sign-in and of the door pass.

## Files modified
`server/door.py`, `static/sign-in.html`, `tests/test_signin.py`
