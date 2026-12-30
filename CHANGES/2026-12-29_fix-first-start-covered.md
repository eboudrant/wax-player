# fix: the first start with music that already plays

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: look at the first start, sheets and menus for faults.

## Design
- When the device already plays, the player bar lay over the pages of the first start and covered "Next". It waits until they are done.

## Changes
- `static/styles.css`: one rule

## Verification
- A page test, on a phone and a desktop, which fails on the code before

## Files modified
- `static/styles.css`, `tests/screenshots/views.spec.js`
