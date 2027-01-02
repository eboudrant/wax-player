# A check for the server in Kotlin

## Intent
`server-kotlin/` was in the repository without any check: a change could break it unseen.

## Design
- The check **Kotlin** compiles the server, its launcher and the library under them, and runs their tests in Java, as `./gradlew test` does by hand. Only when
  `server-kotlin/`, `shared/` or the check itself changes.
- On four machines, each with a part of the test classes (`-Ppart=2/4`), so that it ends within its 12 minutes.
- Nothing is published, and it has no secret. Gradle and every library are compared with the sums in the repository, also those kept from another run.
- Each test class keeps a network that ends at its machine. Where the system allows none, the check is red.

## Changes
- `.github/workflows/ci.yml`: the job. What is marked as checked for `main` now includes it.
- `server-kotlin/build.gradle.kts`: `-Ppart`. `server-kotlin/BUILD.md`, `CLAUDE.md`: said there.

## Verification
- `tests/test_workflows.py`.
- The check itself runs on GitHub only.

## Files modified
- `.github/workflows/ci.yml`, `server-kotlin/build.gradle.kts`, `server-kotlin/BUILD.md`, `CLAUDE.md`
