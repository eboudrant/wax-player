# The first line of a request counts as its headers do

## Intent
The 32 KB that a request has before its body, at the port for outside, hold its first line too.

## Design
- `_Headers` begins with what the first line has used. An address that is longer than all of it gets the same answer: 431.
- What is read of a body that nobody wants is read in pieces of 8 KB.
- The same in both servers.

## Verification
- `tests/test_door.py`, and its pair in Kotlin.

## Files modified
- `server/door.py`, `server-kotlin/server/src/main/kotlin/server/door.kt`, `tests/test_door.py`, `server-kotlin/server/src/test/kotlin/test_door.kt`
