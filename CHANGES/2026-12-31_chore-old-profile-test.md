# A test: nobody is told what plays under an old profile

## Intent
Prompts summary: when a person, or a device of its own, is given another profile, the connection that is open from outside should end as at a removal.
It was thought that it does not.

## Design
It does: before anything more goes out, the door looks whether this is still the same person with the same profile. Only a test was missing that shows it
over a real connection.

## Changes
None in the server.

## Verification
- `tests/test_outside.py`: for both ways to give another profile, not one word more on the open connection, the next one is the new profile's, and the
  others' go on. It fails when the door looks at the person only.

## Files modified
`tests/test_outside.py`
