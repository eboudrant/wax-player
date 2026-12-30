# fix: Back with a dialog or the drawer open

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: look through the web page for faults that a person can meet, on a phone first; each shown by a test that fails before.

## Design
- Back with a dialog open changed the page behind it, unseen. The dialog stayed, and when it was closed the other page was scrolled to a place that
  was not its own; the place of the page before was lost. The dialogs now go with the page they were opened on (`AppModal.leave`).
- The same with the drawer on a phone, where it covers the page. Beside the page, on a wide screen, it stays.
- A dialog that waits for an answer, or a test of a device that is running, stays.

## Changes
- `static/js/modal.js`, `static/js/router.js`

## Verification
- A page test, on a phone and a desktop, which fails on the code before

## Files modified
- `static/js/`, `tests/screenshots/views.spec.js`
