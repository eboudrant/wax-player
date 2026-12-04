# chore: PR workflow and change notes, as in More'Wax

**Date:** 2026-12-04
**Type:** Chore

## Intent

Work the same way as More'Wax from now on: every change goes through a pull request with CI checks, and every
change comes with a Markdown note in `CHANGES/`.

### Prompts summary

1. Asked to adopt the More'Wax approach: a PR with GitHub checks and an `.md` file for every change.
2. After recreating the repo for public release, asked for the same GitHub checks as More'Wax, auto-merge and a merge queue.

## Design

- Same conventions as More'Wax: `feat/`, `fix/`, `chore/`, `docs/` branches; matching commit prefixes;
  one `CHANGES/YYYY-MM-DD_<type>-<slug>.md` per change with Intent, Design, Changes, Verification, Files modified.
- CI mirrors More'Wax's `ci.yml`, with the same job names so the ruleset reads the same: **Python** (matrix 3.12, 3.13,
  3.14; compile, imports, `python -m unittest discover -s tests`), **Python Lint** (ruff check and format),
  **Python Security** (bandit on `server/`), **JavaScript** (node syntax check, no `eval`), **HTML** (script references).
  Jobs that look at `server/` or `static/` pass when those folders do not exist yet. More'Wax's Screenshot Tests job
  needs a Playwright setup and is left for a later PR.
- CI runs on pushes to `main`, PRs against `main` and merge groups. Publishing moved to `docker.yml` (GHCR, after a merge),
  like More'Wax's separate Docker workflow.
- Tests use `unittest` like More'Wax: the spike e2e test moved off pytest fixtures and skips when the tools' dependencies
  are missing. The code is formatted with `ruff format`.
- Repo settings as in More'Wax: auto-merge, delete branch on merge, update branch; "PR checks" ruleset on `main`
  (no deletion, no force-push, required checks, admin bypass). No merge queue: GitHub only offers it on organization repos.
- Phase 0 landed before this workflow, so its note is backfilled.

## Changes

### `CLAUDE.md`
- Conventions section describes the branch, change note, commit prefix and PR steps.

### `.github/workflows/ci.yml`, `.github/workflows/docker.yml`
- More'Wax check jobs; GHCR publish split into its own workflow.

### `tests/test_spike_e2e.py`, `tools/`, `tests/fake_renderer.py`
- unittest instead of pytest fixtures; `ruff format`.

### `CHANGES/` (new)
- This note, and a backfilled note for Phase 0.

## Verification

- `ruff format --check .`, `ruff check .` and `python -m unittest discover -s tests` pass locally (2 spike e2e tests).
- CI checks run on this PR.

## Files modified

| File | Change |
|------|--------|
| `CLAUDE.md` | PR workflow conventions |
| `.github/workflows/ci.yml` | More'Wax check jobs |
| `.github/workflows/docker.yml` | GHCR publish after a merge |
| `tests/test_spike_e2e.py`, `tests/fake_renderer.py`, `tools/*.py` | unittest; ruff format |
| `CHANGES/2026-12-03_feat-phase0-evo-spike.md` | Backfilled note for Phase 0 |
| `CHANGES/2026-12-04_chore-pr-workflow.md` | This note |
