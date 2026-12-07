# chore: CI: a time limit and retries for installing ffmpeg

**Date:** 2026-12-07
**Type:** Chore

## Intent

Twice today a Python job hung for good on `apt-get install ffmpeg` (a package mirror that stops answering), holding the
PR until the run was cancelled and started again by hand.

### Prompts summary

1. After the second hang, a time limit with retries was proposed; the owner said "go ahead".

## Design and changes

- `.github/workflows/ci.yml`, step "Install ffmpeg": each `apt-get` call runs under `timeout 180` with apt's own
  retries (`Acquire::Retries=3`, `Acquire::http::Timeout=30`); three tries, 5 s apart; the step itself is limited to 12
  minutes. A hang now costs at most a few minutes and usually goes through on the next try; a real failure still fails
  the job.

## Verification

- The workflow parses; the PR's own CI runs the new step on the three Python versions.

## Files modified

- `.github/workflows/ci.yml`, `CHANGES/2026-12-07_chore-ci-ffmpeg-timeout.md`
