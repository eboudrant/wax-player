# The guides know both servers

## Intent
The owner: "make sure all the readme and doc are up to date with kotlin". What is true today, for whoever reads or changes the code. What people who install Wax Player read
stays as it is until a release has the Kotlin server.

## Changes
- `README.md`: a line for developers about `server-kotlin/`. And an old mistake: it said that AAC is not read, as `docs/using.md` did.
- `docs/development.md`: which server is which, where a fix and a new feature go, and the check on GitHub. `docs/README.md`, `docs/PLAN.md`, `SECURITY.md`, `shared/README.md`: a line each.
- `server-kotlin/README.md`, `BUILD.md`: GitHub's check. `CLAUDE.md` and `.claude/agents/server-web.md`: the same rules for agents; a rule about the JavaScript tests that no longer holds is gone.

## Verification
- `tests/test_install_docs.py`, `tests/test_name.py`, and the links between these files.

## Files modified
As listed above, and the change note of the Kotlin server: its tests have run by now.
