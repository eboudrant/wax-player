# fix: a screen reader does not read out the covers' file names

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: what cannot be reached with the keyboard, or has no name for a screen reader.

## Design
- Every page, dialog and tab of the drawer was looked at. All that can be clicked can be reached with the keyboard and has a name.
- The covers in lists had no text of their own, and a screen reader may then read their file names. The title is beside each of them, so they are
  marked as there for the eye only (`alt=""`).

## Changes
- `static/js/`: the covers in the lists
- `tests/test_pictures.py`: no picture without a word on it

## Verification
- The new test names ten places in the code before

## Files modified
- `static/js/`, `tests/test_pictures.py`
