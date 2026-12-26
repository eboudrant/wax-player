# Signing in with Google at the port for outside

## Intent
The second step towards wax-player from outside: whoever comes to the second port signs in with Google, and gets in when their address is on the owner's list.
**Prompts summary:** build the sign-in for outside in small steps, each off until the last one is there.

## Design
- **The list decides.** Each address has one profile. Without a list, or with one that cannot be read, nobody gets in. Only addresses that Google calls verified count.
- **The account's own number** is noted at the first sign-in and has to stay the same, since an address can change hands.
- **One visit, one browser.** What goes to Google is made from a secret that only a cookie of the browser holds (state, nonce, PKCE). A code is worth nothing elsewhere.
- **The way back** is built from the name the owner typed, never from what a request says.
- **A session** is a random key in a cookie that scripts cannot read; only its hash is kept. It lasts 90 days without use and ends at once when it is removed, or
  when its person leaves the list, also in the middle of a track.
- **The profile** comes from the sign-in, whatever a request names.
- What changes something has to come from wax-player's own page. Answers are not kept by a proxy on the way.
- **Tries are counted**, and those of a browser that somebody of the list signed in with before apart from everybody else's. Being known that way opens nothing.
- **The disk full, or a file that cannot be read for a moment:** whoever is in stays in, a new sign-in says that it does not work now, and nothing is written over.
- **The page** says what to do, not whose server it is, nor which program. A refused address is shown once, in the browser that asked, and in no address line.
- Google away: whoever is in stays in, and home never asks Google.
- **Still off** (`OUTSIDE=1`, in no guide), and whoever signs in finds nothing yet but who they are: the lists of `server/door.py` say so.

## Changes
- `server/signin.py`: Google, the list, the sessions. `server/door.py`: `/auth/...` and what every answer there says.
- `static/sign-in.html`: the page, one file without a script. `server/admins.py`: reading a cookie, shared.

## Verification
- `tests/test_signin.py` against a pretend Google on this machine: strangers, unverified addresses, another client's answers, codes that were used, taken or meant for
  another visit, invented headers, Google away, a full disk, files changed by hand. The checks were taken out one at a time, and a test noticed each.
- Not tried with Google itself, nor behind a real proxy.

## Files modified
- `server/signin.py`, `static/sign-in.html` (new), `server/admins.py`, `server/door.py`, `server/handler.py`, `tests/test_signin.py` (new), `tests/test_door.py`, `CLAUDE.md`
