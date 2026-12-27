# A client reads two forms of the invitation

## Intent
Whoever writes a client is told of a second form of an invitation's text, so that clients read both. **Prompts summary:** the cases first, the server later.

## Design
- The same six parts, with a slash between: `wax-player://invite/1/<name for outside>/<secret>/<address at home, or ->/<lasting name, or ->`. Nothing is escaped, and there is one way to write it.
- What is wrong in a part is wrong in both forms, so most of the cases stand there twice. A text of more than 1024 characters is no invitation.
- The server makes the first form, as before. Nothing in the server or the page changes.

## Changes
- `shared/cases/invitation.json`: the second form among the good, the newer and the wrong ones, and `longest`. `shared/README.md`.
- `tests/test_invitation.py`: the test reads both, as a client does.

## Verification
- `tests/test_invitation.py`.

## Files modified
- `shared/cases/invitation.json`, `shared/README.md`, `tests/test_invitation.py`
