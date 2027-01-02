# Where new versions come from: the page and the launcher go by the same

## Intent
`WAX_RELEASES_URL` names another place for new versions, for the tests. The launcher takes it from the container's environment only; the server also took it from `data/.env`,
which the launcher does not know. Then the two went by different places.

## Design
The server takes it from the environment only, as the launcher and the Kotlin server do.

## Verification
A test with both, one, and none of them.

## Files modified
- `server/updates.py`, `tests/test_updates.py`
