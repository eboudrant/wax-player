# feat: fix duplicates from the Review list, one by one or several selected; no switch

**Date:** 2026-12-08
**Type:** Feature

## Intent

Fixing duplicates belongs in the Review list itself: one copy at a time, or a selection fixed at once. The owner did
not want the "Allow removing duplicate copies" switch ("won't trust it"): the safeguards are the confirmations, the
trash, the LAN-only rule and the music mount (read-only means the list only reports).

### Prompts summary

1. "I want to be able to fix from the review list, one by one or select and fix." The plan was shown.
2. "I don't want 'Allow removing duplicate copies'... won't trust it." Asked what protects the files without it:
   "No switch, confirmations only".

## Design

- **No switch**: `allow_file_removal` and `POST /api/library/removal` are gone. Fixing works when the music folder is
  writable and the request comes from the LAN; otherwise the Review list says why and only reports.
- **One by one**: **Fix…** on a copy (was Remove…): the file list, then the album title typed.
- **Several**: a checkbox per warning (errors stay one by one: no copy is kept there), **Select all**, **Select the
  same files** (the safest), **Fix selected (N)…**; "Keep this one" still picks the copy kept in each group. The first
  confirmation lists every copy to remove and the copy kept, with the totals; the second asks for exactly
  `REMOVE <count>`.
- **Server** (`server/trash.py` `plan_many`, `remove_many`): every item is checked before anything moves (a duplicate
  pair, the kept copy there, a copy selected once, no copy both removed and kept); one bad item and nothing moves. If a
  move fails part way, the answer says what moved and what did not; the owner's data of a copy that moved goes to its
  kept copy. One rescan at the end.
- Selections and "Keep this one" choices are kept per group (its albums' ids), so the list refreshing after a rescan
  never points them at another group.

## Changes

- `server/trash.py`: no switch; `_move` shared; `plan_many`, `summary`, `remove_many`, `batch_word`.
- `server/handler.py`: `/api/library/remove/batch/plan`, `/api/library/remove/batch`; `/api/library/removal` removed.
- `static/js/settings.js`, `static/index.html`: the switch removed; the Review list's bar, checkboxes, Fix… and Fix
  selected; refresh after the rescan.
- Demo (`demo/fake-api.js`), README ("Fixing duplicate copies"), install skill, compose comment, CLAUDE.md.

## Verification

- `tests/test_trash.py` (13): no switch, several at once with exactly `REMOVE 2`, one bad item and nothing moves
  (not a duplicate, twice, removing a kept copy, through the tunnel), a move failing part way.
- `tests/demo.test.js`; screenshot tests: the list with its bar, one fix, several selected (`fix-selected-step1.png`);
  the suite twice in a row without retries.
- End to end on a generated sample library (test server on another port, no devices): no switch shown; the error album
  fixed one by one (only its 2 tracks); "Select the same files" + a 3-copy group, `REMOVE 2` refused, `REMOVE 3`
  moved 3 copies (whole folders with cover and Synology `@eaDir` thumbnails); the 24/96 and kept copies untouched;
  1 warning left as expected.
- `ruff format`, `ruff check`, `bandit`, the full unittest suite (212).

## Files modified

- `server/trash.py`, `server/handler.py`
- `static/index.html`, `static/js/settings.js`
- `demo/fake-api.js`, `tests/demo.test.js`, `tests/test_trash.py`
- `tests/screenshots/views.spec.js`, screenshots (`duplicates.png`, `fix-selected-step1.png`, ...)
- `README.md`, `skills/install-wax-player/SKILL.md`, `docker-compose.synology.yml`, `CLAUDE.md`
