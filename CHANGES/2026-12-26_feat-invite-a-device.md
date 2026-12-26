# A device is let in from outside by an invitation

## Intent
Settings > Outside lets people in who sign in with Google, in a browser. Some devices have no such sign-in, and some people no Google account. An admin can now invite a device: a
square code that is scanned once.
**Prompts summary:** build the invitation of a device; the owner saw the page's pictures and agreed.

## Design
- **The code** says the name for outside, a secret, and where the server is at home, when it knows that. It is no web address, so a camera finds nothing to open in it.
- **One invitation at a time**, only in memory and only as a hash. It is good once, for 15 minutes, and ends when its window is closed, with the switch, the admin PIN, the name for
  outside or its profile.
- **The device makes its own key**, 32 random bytes, and sends it with every request in a header. Here only its hash is kept, with a name, the profile and the last use. An invited
  device has what a person who signed in has outside: the same list of what answers, and never the settings.
- **"Signed out" is said only when that is sure.** A file that cannot be read or a wrong clock is "trouble": the device tries again and does not lose its key.
- A request with a key is never answered with a redirect and never gets a cookie.
- `/api/hello` tells a stranger at that port that this is wax-player, and nothing else: the sign-in page there says so already.
- **The page**: who it is for is always asked; the window sees by itself that the device came in; browsers and devices are one list, with **Remove all**.
- The button is shown once a client that can scan was at this server, at home: to everybody else it would be a button for nothing. `/api/hello` is what such a client asks first;
  a browser, curl or another wax-player does not count. It is noted once, in `settings.json`, and opens nothing.
- A device belongs to a profile, not to an address: taking a person off the list leaves the devices that were invited for that profile, and the question says so.
- **Remove all** counts at once, also when it cannot be written down: then until the next start.
- The square code is drawn by the page itself, without a library and without asking anybody, as the text is a secret while it is good.

## Changes
- `server/invitation.py` (new), `server/door.py`: `/auth/join`, the key. `server/handler.py`: `/api/outside/invite`, `/api/outside/device`, and `/api/outside/browsers/remove` with
  `{"all": true}`. `data/devices.json` (0600, in no backup). `server/hello.py`: `invitations`, `met`.
- `static/js/invite.js`, `static/js/qr.js` (new), `static/js/outside.js`.
- `shared/cases/invitation.json` (new): texts, and what each answer means. `shared/README.md`. The guide for listening from outside: Remove all.

## Verification
- `tests/test_invitation.py`: the texts as a device reads them, once and never twice, too old, taken back, lost answers, full disk, wrong clock, 90 days, removed while music plays,
  what an invited device may ask, and that no secret reaches the log or the page's answers.
- `tests/qr.test.js`: codes of five sizes that a real decoder read back letter for letter. By hand too: a picture of the page was read, and what it said let a pretend device in.
- Page tests for the window's every state, with pictures.

## Files modified
- `server/invitation.py`, `server/door.py`, `server/handler.py`, `server/hello.py`, `server/signin.py`, `static/index.html`, `static/styles.css`, `static/js/{invite,qr,outside,settings}.js`,
  `shared/`, `docs/listen-from-outside.md`, `CLAUDE.md`, tests
