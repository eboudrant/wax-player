# Small faults: two things at the same moment

## Intent
Prompts summary: the server was read through for what goes wrong when two things happen in the same moment. Three small ones of it.

## Design
- Google Drive: an answer about a code that is no longer wanted (disconnected, another client, a newer code) is dropped, and Google is told so. Nothing of it is said at the new code. Each code has a
  thread of its own, which ends with it.
- Removing a profile no longer writes back what another person chose in that moment, private listening for one.
- The first sign-in of somebody who is on the list holds also when the list is read anew in between.

## Verification
- `tests/test_gdrive.py`, `tests/test_profiles.py`, `tests/test_signin.py`: one for each, with the other thing happening in between.

## Files modified
`server/gdrive.py`, `server/profiles.py`, `server/signin.py`, `tests/`
