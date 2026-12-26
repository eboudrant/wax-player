# Settings for listening from outside

## Intent
The third step towards wax-player from outside: the owner sets it up, says who may come in, and sees and ends what is signed in.
**Prompts summary:** build the sign-in for outside in small steps, each off until the last one is there; the pages as they were drawn.

## Design
- **One page, two faces.** Until it is on: four steps in their order (the address, Google, who may come in, the switch), each with what is missing. After that: the
  switch, the people, the browsers that are signed in, and the set-up below.
- **A switch that means it.** The port opens and closes with it, at once. Off, nobody is signed in there, and home's port goes on refusing who comes from outside. It cannot be turned on without an address, Google and somebody
  on the list.
- **A person** is an address and one profile. Another profile counts from their next request. Taken off the list, they are out of every browser.
- **At home only**, and an admin's once there is a PIN: reading it too. The secret goes in and never comes out.
- **Still not offered:** the page is there with `OUTSIDE=1` only, which is in no guide.

## Changes
- `static/js/outside.js`, Settings > From outside, with its entries in the search of Settings.
- `/api/outside` and what is posted under it; `server/signin.py` changes the list; `server/door.py` `follow` opens and closes the port.

## Verification
- `tests/test_signin.py`, `tests/test_door.py`, `tests/test_admins.py`: from nothing to somebody who is in; out at once; nobody without the PIN; never from outside; a full disk; a list
  that cannot be read is not begun anew.
- Page tests with pictures: the steps, and the page once it is on.
- Not tried with Google itself.

## Files modified
- `static/js/outside.js` (new), `static/js/settings.js`, `static/index.html`, `static/styles.css`, `server/handler.py`, `server/signin.py`, `server/door.py`, `server/admins.py`, `server.py`,
  `demo/fake-api.js`, `tests/`, `CLAUDE.md`
