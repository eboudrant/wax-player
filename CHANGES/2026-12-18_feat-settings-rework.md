# feat: Settings in categories, with a box to find a setting

## Intent
The owner finds the Settings page "too packed, hard to find items": one long page of eight sections where everyday controls sit
between rare and risky ones.

Prompts summary:
- "Rework it so each setting is easy to find": survey the page, propose a structure with a plan and an interactive demo as PR
  artifacts, wait for the owner's OK, then build it in the same PR. Only the layout and the navigation change.

## Design
See `docs/settings-rework.md`: seven categories in three groups (Listening, Library, Your data), each with a one-line summary of its
state; a "Find a setting" box that also knows other words for each setting; pages that open on their own on a phone and beside the
list on a desktop, each with its own address (`#settings/<page>`); what cannot be undone (Empty trash, Restore) in a "Careful" box at
the end of its page.

Status: plan, waiting for the owner's OK. Nothing built yet.

## Changes
- `docs/settings-rework.md`: the survey of today's page and the plan.

## Verification
- The interactive demo (a PR artifact) was tried in a browser: search and jump, phone and desktop, the theme switch.

## Files modified
- `docs/settings-rework.md`, `CHANGES/2026-12-18_feat-settings-rework.md`
