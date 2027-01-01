# A device whose profile is gone still knows its server

## Intent
Prompts summary: a client asked "are you at home" at each opening, as the server gave no proof of itself to a device whose profile is gone.

## Design
- The proof (`/api/outside/prove`) lets nobody in. It only shows a device that this is the server it knows. So each device that is on the list gets it, whatever became of its profile; one that a
  person let in, for as long as that person is on the list as they were.
- Removed, ended or off the list: none, as before. Outside nothing changes: without a profile a device does not get in.

## Verification
- `tests/test_invitation.py`, `tests/test_letin.py`: each of these.

## Files modified
`server/invitation.py`, `tests/`
