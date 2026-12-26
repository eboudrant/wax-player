# One release at a time

## Intent
Two dry runs of the release started in the same second by chance. Two real ones would push images and make a tag at the same time.
**Prompts summary:** let two runs of the release never overlap.

## Design
- All runs of `release.yml` are one group, dry runs too. A second one waits until the first has ended. One that runs is never cancelled: a release that is stopped half
  way can leave an image without its tag, or a tag without its release. Only one can wait: GitHub drops it, not begun yet, when a third one is started.

## Changes
- `.github/workflows/release.yml`: the group. `tests/test_workflows.py`: it stays so.

## Verification
- The new test fails without the group. It can only be seen at work at the next release: a dry run and the real one started after each other.

## Files modified
- `.github/workflows/release.yml`, `tests/test_workflows.py`
