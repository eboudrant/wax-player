# GitHub runs every JavaScript test

## Intent
One of the tests, `tests/likes-said.test.js`, was never run by the checks.
**Prompts summary:** the test that GitHub does not run, left over from an earlier review.

## Design
The check had a list of names, and that one was forgotten. It takes all of `tests/*.test.js` now, so a new one cannot be.

## Changes
- `.github/workflows/ci.yml`: the pattern in place of the list.

## Verification
- 97 tests pass, 96 before. `tests/test_workflows.py` looks at the line.

## Files modified
- `.github/workflows/ci.yml`, `tests/test_workflows.py`
