# A device takes its invitation at home

## Intent
An invitation is redeemed at the address for outside. In many homes that address leads nowhere from inside, so the device that is beside the admin
could not use the code it had just scanned.
**Prompts summary:** second half of the invitations, agreed with their look; a pull request of its own.

## Design
- At home a device takes the invitation at the port for home (`POST /api/outside/reserve`). From then on only its key can redeem it, outside, by the
  same `/auth/join`, within 30 days.
- That port speaks plain http, so only hashes go there: of the invitation's secret and of the device's key. Who listens in cannot come in with them,
  as `/auth/join` wants what they were made of. They could take the invitation first: then the right device hears "used", and the admin sees another one.
- Until it is redeemed it opens nothing. A request with that key is told "trouble", not "signed out": the device keeps its key.
- It is kept in `data/devices.json`, so a restart does not end it. It ends when it is removed, with the switch, the PIN, the name for outside, or
  its profile. Each opening of the door, and each name, has a mark of its own
  (`opened` in the settings): what was given out before is over, also when that could not be written into the devices' file. A file that cannot be read
  or a clock that is wrong ends nothing. At most 10 wait. 26.24.0 and before keep that mark but make no new one: closed and opened there after going
  back to it, the door still lets in who waited, within its 30 days.
- An admin sees it under **Signed in now** as "Waits for its first time outside, until 25 January", with **Remove**; it is not counted as signed in.
  The window with the code says that the device has it.
- Everybody at home may ask, as who has an invitation is no admin. Without an invitation that is good, nothing is written.

## Changes
- `server/signin.py`: `opened`. `server/invitation.py`: `reserve`, `tidy`, and `redeem` for a device that waited. `server/handler.py`, `server/admins.py`, `server/door.py`.
- `static/js/invite.js`, `static/js/outside.js`: the window and the line in the list.
- `shared/README.md`, `shared/cases/invitation.json` (`hash`): for whoever writes a client.
- `server.py`: a second stop signal while the last answers go out ends it without a traceback. `tests/test_stop.py` starts no search for players.

## Verification
- `tests/test_invitation.py` (`AtHomeTest`): taken at home and in outside, the same again, another device, after a restart, everything that ends it,
  files that cannot be read or written, a clock that is wrong
  for a moment or at a start, a request in the very moment in which it is let in, the limit.
- A page test with a picture. All the Python and JavaScript tests pass.

## Files modified
- `server/invitation.py`, `server/signin.py`, `server/handler.py`, `server/admins.py`, `server/door.py`, `static/js/invite.js`, `static/js/outside.js`, `shared/README.md`,
  `shared/cases/invitation.json`, `demo/fake-api.js`, `CLAUDE.md`, `tests/test_invitation.py`, `tests/test_admins.py`, `tests/screenshots/`, `server.py`, `tests/test_stop.py`
