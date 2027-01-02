# The calibration's clicks are made once, also when two ask at the same time

## Intent
Two first requests for the click track at once could end in an error for one of them. Found by the check that runs both servers beside each other.

## Design
The file is made under a lock: who comes second waits and finds it there. In both servers.

## Verification
- `tests/test_calibration.py`, `test_calibration.kt`: four at once, made once, and each gets it.

## Files modified
- `server/calibrate.py`, `server-kotlin/server/src/main/kotlin/server/calibrate.kt` and their tests
