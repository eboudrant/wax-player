# feat: an invitation for at home, and a removed device is told

## Intent
Prompts summary: an invitation should also work for people who listen only at home, a device should be in with one step, and "Remove" should mean removed.
Until now an invitation needed Wax Everywhere, a device that took it at home had to be opened outside once, and one that was removed could not hear it at home.

This is the server's part. It only adds to the API: a client of today goes on as before.

## Design
- **For home only.** While Wax Everywhere is off, an invitation is for home only. It needs no name for outside, no sign-in and no PIN. Such a device stands in a
  part of its own in `devices.json`, which the port for outside does not read: turning Wax Everywhere on later lets nobody in.
- **One step.** `POST /api/outside/join` at home. Neither the invitation's secret nor the device's key is sent, only hashes, and what the server keeps of the key
  comes covered. Both sides show that they know the code. While Wax Everywhere is on, the device is in at both ports at once.
- **Still in?** `POST /api/outside/prove` takes `"gone": true`. A removed device hears `removed`, with a proof. One that the server does not know hears
  `no_device`, without a proof, so a client must take nothing away for it. Everything else means that it cannot be told.
- The last 200 removed devices are remembered, with no more than an id and what the proof needs.
- "Remove all" for who comes in from outside leaves the devices for home.
- A device that joins again can give up its old place in the list.

Stored: two new parts in `devices.json`, "home" and "gone". Nothing that is there changes. A version from before does not read them, and drops them when it writes the file.

## Changes
- `server/invitation.py`: `join`, codes for home only, "home" and "gone", `prove` with "removed" and "no_device", last use at home.
- `server/handler.py`, `server/admins.py`: the new address; without a PIN only the devices for home are shown and changed.
- `server/door.py`: closing the port ends an invitation for outside, not one for home.
- `server/hello.py`: `joins_home`.
- `shared/`: every value and every answer as cases, for all clients.

## Verification
- `tests/test_invitation.py` `JoinTest`: 18 tests, among them somebody who reads along, eight devices at once, a lost answer, a full disk, a restart, no PIN, an
  older version that wrote the file, and Wax Everywhere turned on later.
- The whole Python suite, `ruff`, and the JavaScript tests.

## Files modified
`server/invitation.py`, `server/handler.py`, `server/admins.py`, `server/door.py`, `server/hello.py`, `shared/cases/invitation.json`, `shared/README.md`,
`tests/test_invitation.py`, `tests/test_admins.py`, `tests/test_outside_switch.py`, `CLAUDE.md`
