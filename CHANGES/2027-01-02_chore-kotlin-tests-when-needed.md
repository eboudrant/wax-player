# The Kotlin tests run when a Python test changes

## Intent
GitHub skips the Kotlin tests when nothing of the Kotlin server changes. Some of them read other files, such as the words of the web app, so a change there could make them red and nobody would see it.

Prompts summary: a test that was skipped would have been red; the list of files must not be one that gets old.

## Design
- Nearly every Kotlin test is the twin of a Python test. When both read the same files, a change that breaks one breaks the other, and the Python tests always run.
- So the Kotlin tests now also run when a Python test changes, and a new test looks that twins read the same files.
- All else is skipped as before: a change of the web app alone starts no Kotlin test.

## Changes
- `.github/workflows/ci.yml`: the paths of the check **Kotlin** also have `tests/*.py` and `launcher/runtime.json`.
- `tests/test_kotlin_twins.py`.

## Verification
- The test names the one case that had slipped through, in a pull request that is still open.
