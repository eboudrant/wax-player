# What the port for outside answers is for one person

## Intent
A reading of the port for outside before the release, with security in mind. That port is closed, and not ready for everybody yet.
**Prompts summary:** build it, keep security in mind, let's plan for a release today.

## Design
- Every answer there says that it is for one person, in one place for all of them, those that are added later too. At home nothing changes.
- What comes along with a request that is refused is not waited for as long as before.

## Changes
- `server/door.py`: that place, and an end to the waiting.

## Verification
- A test that asks for pages, answers, covers, files of the page and music, whole and in parts, as somebody who is signed in and as nobody; and one with a sender that never ends.

## Files modified
`server/door.py`, `tests/test_outside.py`
