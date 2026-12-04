# chore: keep personal Claude Code settings out of the repo

**Date:** 2026-12-04
**Type:** Chore

## Intent

The repo is public. `.claude/settings.local.json` holds personal Claude Code permissions for this checkout and must not
be committed by accident.

### Prompts summary

1. Asked how to let Claude Code turn on PR Auto-fix without a prompt each time; added a local permission rule.

## Design

Ignore `.claude/settings.local.json` in `.gitignore`. The shared `.claude/launch.json` (local preview config) stays tracked.

## Changes

### `.gitignore`
- `.claude/settings.local.json`.

## Verification

- `git check-ignore .claude/settings.local.json` matches; `git status` no longer lists the file.

## Files modified

| File | Change |
|------|--------|
| `.gitignore` | Ignore personal Claude Code settings |
| `CHANGES/2026-12-04_chore-ignore-local-settings.md` | This note |
