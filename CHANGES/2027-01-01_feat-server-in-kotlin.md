# The server in Kotlin, beside the Python one

## Intent
Prompts summary: the source of the server in Kotlin belongs in this repository, open source under MIT as the rest.

## Design
- `server-kotlin/` is the Python server (`server/`, `launcher/`, their tests) converted line by line to Kotlin/Native, as of 27.6.0. It becomes one program for Linux, without
  Python or Java.
- Nothing changes for anybody who uses Wax Player: every release, the Docker image and the updates run the Python server. Nothing here builds, starts or publishes the Kotlin one.
- It lies beside `server/`, so that its tests and its comparing tools find the Python server one folder above.
- `base/` is derived from parts of Python's standard library: Python's licence and the notices of its authors lie in it. Our own code stays under MIT.
- Three answers are new and only this server gives them (`server-kotlin/shared/`): all bookmarks of a profile, why a device is not let in any more, and the format of the track that
  plays. `/api/hello` names the first and the last.
- The image cannot hold it (`.dockerignore`, and the `Dockerfile` copies `server/`, `static/`, `server.py` and `launcher/` only), and a release packs `server.py`, `server/` and
  `static/` only (`tools/make_release.py`).

## Changes
- `server-kotlin/`: the library under it (`base/`), the server, its launcher, their tests, the build, and the tools that compare both servers.
- `docs/credits.md`: a line about its parts by others.
- `renovate.json`: nothing is proposed for its build files yet. `pyproject.toml`: ruff leaves its tools out, which are not in our format yet.
- `CLAUDE.md`: where it is.

## Verification
- `ruff format --check .`, `ruff check .`, and this repository's 4,042 Python tests, in a closed sandbox: 4,019 pass. The other 23 (`test_outward.ByOtherMeans`, one of `test_meters`)
  need what it forbids, and fail there on `main` too.
- An update's list of files (`make_release.app_files`) has nothing of `server-kotlin/`.
- The program for Linux (x64) was built from this folder with `tools/linux.sh`. The Gradle build passed on GitHub before the merge: 4,198 tests, none failed, 27 skipped.

## Files modified
`server-kotlin/` (new), `.dockerignore`, `docs/credits.md`, `renovate.json`, `pyproject.toml`, `CLAUDE.md`
