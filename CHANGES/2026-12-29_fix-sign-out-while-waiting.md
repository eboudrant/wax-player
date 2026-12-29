# fix: a device that was not in yet can sign itself out

## Intent
Prompts summary: "I see a lot of duplicate devices in the settings", after the same device was invited once with the square code and once with the 8 digits.

## Design
- A device that takes its invitation at home is in the list as "Waits for its first time outside". Invited once more before that, it stood there twice, for up to 30 days: the server had no answer for a sign-out from a device that was not in yet.
- Now `POST /auth/out` at the port for outside takes that line away. It is the one thing such a device can do there: everything else is answered as before, and its invitation is good for nobody afterwards.
- A client has to send it for the invitation that it replaces. No new field, nothing new is stored, nobody new gets in.

## Changes
- `server/invitation.py`: `give_up`
- `server/door.py`: asked for a sign-out only, when the key is not let in

## Verification
- `tests/test_invitation.py`: invited twice, the first line goes and the second comes in; every other path stays closed; a sign-out that could not be written down is not said to be done; one that comes in at the same moment; after its 30 days; an invitation that is still open.

## Files modified
- the files above
