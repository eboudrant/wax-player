# fix: two tests that now and then looked a moment too early

## Intent
Two tests failed now and then on GitHub with nothing wrong in wax-player: one on PR 139, one on `main` after PR 140. Either could
block a pull request or a release.

Prompts summary:
- "Yes, fix them" (the Google Drive sign-in test and the launcher's update test).

## Design
- **Google Drive sign-in.** `gdrive.poll_once` saves the sign-in, then forgets the pending code. The test waited for the first and
  checked the second. It now waits for both.
- **The launcher's update.** The launcher notes that the trial is over, then deletes the versions it no longer keeps. The test waited
  for the first and counted the versions. It now waits until the old version is gone.
- **Tests only.** Both orders are right as they are: what matters is saved first, and the cleaning up comes after.

## Changes
- `tests/test_gdrive.py`: `until_connected`, used by `connect` and by the sign-in test.
- `tests/test_launcher.py`: `test_an_update` waits for the older version to be deleted before it looks at what is kept.

## Verification
- With a 1.5 s pause put in each gap, in a copy: both old tests fail with the messages seen on GitHub, both new ones pass.
- On the real code, the two tests 5 times in a row: all pass. `tests.test_gdrive` and `tests.test_launcher` pass; `ruff` passes.

## Files modified
- `tests/test_gdrive.py`
- `tests/test_launcher.py`
- `CHANGES/2026-12-19_fix-flaky-tests.md`
