# fix: disabled secondary buttons look disabled

**Date:** 2026-12-04
**Type:** UI fix

## Intent

On the Settings page, Remove is disabled when only one music folder is left, but it looked exactly like an active
button (the ghost button style had no disabled state). Same for "Clear upcoming" with an empty queue.

### Prompts summary

1. Found while checking the new Settings page in the browser after the overnight work.

## Design

`.btn-ghost-new:disabled`: dimmed, "not allowed" cursor, no hover highlight.

## Verification

- CSS only; the Settings page Remove button renders dimmed with a single folder.

## Files modified

| File | Change |
|------|--------|
| `static/styles.css` | Disabled state for ghost buttons |
