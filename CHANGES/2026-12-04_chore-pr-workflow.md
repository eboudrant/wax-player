# chore: PR workflow and change notes, as in More'Wax

**Date:** 2026-12-04
**Type:** Chore

## Intent

Work the same way as More'Wax from now on: every change goes through a pull request with CI checks, and every
change comes with a Markdown note in `CHANGES/`.

### Prompts summary

1. Asked to adopt the More'Wax approach: a PR with GitHub checks and an `.md` file for every change.

## Design

- Same conventions as More'Wax: `feat/`, `fix/`, `chore/`, `docs/` branches; matching commit prefixes;
  one `CHANGES/YYYY-MM-DD_<type>-<slug>.md` per change with Intent, Design, Changes, Verification, Files modified.
- CI now runs on pushes to `main` and on pull requests against `main` only. Before, it also ran on every branch push,
  so each PR would have been checked twice. The GHCR publish job still runs only on pushes to `main`, that is after a merge.
- Phase 0 landed before this workflow, so its note is backfilled.

## Changes

### `CLAUDE.md`
- Conventions section describes the branch, change note, commit prefix and PR steps.

### `.github/workflows/ci.yml`
- `push` and `pull_request` triggers limited to `main`.

### `CHANGES/` (new)
- This note, and a backfilled note for Phase 0.

## Verification

- CI checks run on this PR.

## Files modified

| File | Change |
|------|--------|
| `CLAUDE.md` | PR workflow conventions |
| `.github/workflows/ci.yml` | CI triggers limited to `main` and PRs against it |
| `CHANGES/2026-12-03_feat-phase0-evo-spike.md` | Backfilled note for Phase 0 |
| `CHANGES/2026-12-04_chore-pr-workflow.md` | This note |
