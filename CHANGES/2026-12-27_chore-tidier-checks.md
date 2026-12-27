# Tidier checks

## Intent
The checks of a pull request, a little tidier. **Prompts summary:** small clean-ups after a look at the whole repository.

## Design
- The checks fetch the code and keep nothing of it but the code.
- The three packages of the tests have a fixed version each. Renovate brings new ones, as for everything else.
- Tests for what had none yet: one person with too many browsers, the page packed and not, and what a sign-in or an invitation says when the disk is full or the data folder is away.
- A name in `server/history.py` that nothing used is gone.

## Changes
- `.github/workflows/ci.yml`, `requirements.txt`, `server/history.py`, `tests/test_outside.py`, `tests/test_invitation.py`, `tests/test_signin.py`

## Verification
- All the Python tests; the checks of this pull request run in the new way themselves.

## Files modified
- the files above
