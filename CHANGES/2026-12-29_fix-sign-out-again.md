# fix: a sign-out that could not be written down can be asked for again

## Intent
Prompts summary: when a device signs out and the server's disk is full, the second try should not be told that all is done.

## Design
A device that signed out while the server could not write it down got a 500, and is out from that moment. Asked again, the server said "signed out" without a look at its file, where the device still was: after a restart it was back in the list. Now the second try writes it down, and only then says so. It is answered with a 500 as long as it cannot be written down.

## Changes
- `server/invitation.py`: `give_up`; `server/door.py`: its words

## Verification
- `tests/test_invitation.py`: a full disk, twice, then room again, then a restart

## Files modified
- the files above
