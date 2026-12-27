# A person can let a device in from outside

## Intent
A device comes in at the port for outside with an invitation, which is made at home. Who is away and has a new device had no way in. Prompt: build the sign-in for a device through one's own server, as planned.

## Design
- The device opens `/auth/device` in the system's own browser for signing in. The person signs in as always, and is asked "Let this device in?", with the name it calls itself. The question comes each time.
- A browser that was signed out stays so: it gets a cookie for this one question, for ten minutes.
- The press counts once, from the question itself. It makes a code: one use, two minutes, only in memory, tied to what the device asked with, the name, the person and this opening of the port.
- The code goes to one fixed way back, with the server's own name beside it. The device compares that name before it sends anything, and shows a proof that it kept: a code that somebody caught is worth nothing.
- The device belongs to the person, not only to a profile: it listens as the profile they have now, and is out once they are off the list. Ten for each person.
- They are kept in a part of `devices.json` of their own. An older version does not read it, so it lets none of them in: they sign in again after going back.
- In the list at home a new one is on top and marked, until somebody presses Seen.
- "Remove all" at home also ends what is under way.
- Nothing changes for browsers and for invited devices.

## Changes
- `server/letin.py`: the question, the press, the code. `server/door.py`: `/auth/device`, its page, `code` in `/auth/join`.
- `server/invitation.py`: devices of a person. `server/signin.py`: who signed in, without a session.
- Settings > Outside: "New. Let in from outside by ...", Seen.
- `signs_in` in `can` of `/api/hello`; `shared/README.md`, `shared/cases/sign-in.json`.

## Verification
- `tests/test_letin.py`, all other Python and JavaScript tests, a page test with its pictures.
- In the web engines of Chrome and Apple on a computer, with invented data and a pretend Google: the browser says where the press comes from, and the page's rule lets the way back through. With a stricter rule, as a control, it was blocked.
- Not tried: on a real device, and with the real Google.

## Files modified
`server/letin.py`, `server/door.py`, `server/invitation.py`, `server/signin.py`, `server/handler.py`, `server/hello.py`, `static/sign-in.html`, `static/js/outside.js`, `shared/README.md`, `shared/cases/sign-in.json`, `tests/test_letin.py`, `tests/screenshots/views.spec.js`, two pictures
