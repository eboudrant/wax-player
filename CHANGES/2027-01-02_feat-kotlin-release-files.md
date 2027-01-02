# A release can carry the Kotlin server

## Intent
The way of a release with the Kotlin server, ready and tested, while releases stay as they are: no program is named yet, so the next release has the Python server.

Prompts summary: what is missing for a release on the Kotlin server, and what of it can GitHub check.

## Design
- `server-kotlin/starter/programs.txt` names the programs that a release may carry, by their SHA-256. While it is empty nothing changes.
- A release builds both programs anew, each on a machine of its own without a secret, and stops when one is not the one that is named.
- New order in `release.yml`: pack without the key, build the image from the very files of the zip, test it, then sign. With programs the image is tested on arm64 too.
- From one server to the other only as a large change (`--kind manual`), in both directions.

## Changes
- `tools/make_release.py`: `--programs`, `--unsigned`, `--image`, `--sign`. `tools/pack_release.sh` puts them together.
- `server-kotlin/starter/make.py`: its work is a function that `make_release.py` calls.
- The image's tests know the Kotlin server's process, and make their versions from the files that the image was built from.

## Verification
- `tests/test_release_programs.py`: another program, a cut list, a missing file, another notice: refused, each one.
- A made-up next version packed as today: all 331 files of the image are those of the commit.
- The same with two real programs: 231 files, a zip of 18.4 MB (20 MB is the most an image takes).
- The whole way up to the signature on GitHub, on amd64 and arm64: both programs built there, packed, the image made and its tests run.
- Not yet: a dry run of `release.yml` itself, which comes before its first use. An automatic night with the Kotlin server is tried by hand: the test shortens two waits in Python files.

## Files modified
- `.github/workflows/release.yml`, `tools/make_release.py`, `tools/pack_release.sh`
- `server-kotlin/starter/make.py`, `server-kotlin/starter/programs.txt`, `server-kotlin/starter/README.md`
- `tests/docker-smoke.sh`, `tests/docker-smoke-all.sh`, `tests/docker-update-smoke.sh`, `tests/test_release_programs.py`
