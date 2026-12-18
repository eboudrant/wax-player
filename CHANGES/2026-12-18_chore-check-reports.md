# chore: failed checks as a page on the pull request

## Intent
See why a check failed from the pull request itself, without downloading the run's zip.

Prompts summary:
- "could artifact be used to publish failed screenshot diffs or other failed check reports?"
- "Yes, build it"

## Design
- GitHub's pull request artifacts (the Artifacts tab, public preview): a failed run puts one page there, tied to the commit
  that was tested. When the check passes again, the page is taken away (the API's DELETE), so a page there means a failure now.
- **Screenshot Tests**: Playwright also writes its JSON report. The page lists the tests that failed in the end (one that
  passed on its retry is not listed). Each comes with its error, cut to what failed and the test's lines, and the actual,
  expected and difference pictures side by side. No script: GitHub does not run any in an artifact. The pictures are
  inside the page (data: URLs), once each, so the page still works after the run's files expire. Pictures for the first
  8 failures only (about 150 KB each), the others are named. GitHub took a 2.5 MB page in a test.
- **Python** (each version): the run's output is kept, and the page lists every FAIL and ERROR with its traceback, as
  Markdown. One page per Python version, so the three runs do not overwrite each other.
- Standard library only (`tools/check_report.py`), as for the server. Only pull requests from this repository: a fork's run
  gets no token that can write. These steps never fail the job (`continue-on-error`), and the check itself is unchanged.
- Permissions: `pull-requests: write` for these two jobs only; the workflow stays `contents: read`.

## Changes
- `tools/check_report.py` (new): `screenshots`, `python`, `publish`, `remove`.
- `.github/workflows/ci.yml`: JSON report for Playwright, the unit tests' output kept, the report and removal steps.
- `CLAUDE.md`: a line on the reports.

## Verification
- `tests/test_check_report.py`: failures picked from a Playwright report (a retry that passed is left out), the page's
  pictures (each once) and escaping, more failures than shown, a run with no report, unittest output with a FAIL and an
  ERROR, a crash, and publishing and removing against a pretend API.
- A real run in the test image with a style changed on purpose: 4 screenshot tests failed, and the page shows their
  pictures and errors. It is this pull request's artifact, as a sample.
- On this pull request's own CI: the removal steps run (nothing to remove) with the job's token.

## Files modified
- `tools/check_report.py` (new), `tests/test_check_report.py` (new), `.github/workflows/ci.yml`, `CLAUDE.md`
