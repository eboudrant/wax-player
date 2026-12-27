# The invitation's code has a form of its own

## Intent
The square code of an invitation holds a text of its own form, which only a client of wax-player reads. **Prompts summary:** the server's half of the second form, after the cases.

## Design
- `wax-player://invite/1/<name for outside>/<secret>/<address at home, or ->/<lasting name, or ->`, as `shared/cases/invitation.json` has it. The server makes this one only.
- No https address: a browser would open it and keep the secret in its history.
- What a device sends to redeem an invitation is as before. An invitation is good for 15 minutes, so none in the old form is left after an update.
- The code is as large as before for a usual name.

## Changes
- `server/invitation.py`: `text`. `shared/README.md`.

## Verification
- `tests/test_invitation.py` against the shared cases; `tests/qr.test.js`: two codes of the new form, read back letter for letter by a real decoder.

## Files modified
- `server/invitation.py`, `shared/README.md`, `tests/test_invitation.py`, `tests/qr.test.js`
