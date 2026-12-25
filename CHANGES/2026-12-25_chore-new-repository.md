# A repository of its own for the server and the page

## Intent
wax-player goes on here, from its version 26.15.0. Versions before are still on Docker Hub.

## Changes
- The history starts again with one commit.
- `shared/` describes the API for every client: examples, shapes and cases.
- `tools/last-release/` has the signed list of 26.15.0: the first release from here carries on from it, so installed servers update as before.
- Smaller copies of music for clients that keep it (`GET /api/files/<id>?small=1`).

## Verification
All tests, and a release as a dry run.
