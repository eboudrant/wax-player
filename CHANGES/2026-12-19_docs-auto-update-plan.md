# docs: a plan for automatic updates

## Intent
The plan for wax-player installing new versions by itself, for the owner's OK before any code.

Prompts summary:
- "For auto update we need: zero click, like hot fix or minor features; user manually click to update; a way to flag a build to be
  updated manually because large change. Anything else?"
- "Yes, in that order" (0.10.0, 0.10.1 with the Update button, then this).
- "Maybe we could version using some terminology easy to read for both image and code", then "Yes, with the names".

## Design
- The kinds of release, signed with it; a large change carried along by later releases, so that none slips past.
- When it installs: an hour at night, nothing playing, after a day as the latest release (none when urgent).
- Nothing new is needed from the launcher, so no new image.
- Two names: App (the version that runs) and Base (the image around it, a plain count).

## Changes
- `docs/auto-update.md`: the plan.
- `docs/self-update.md`: a link to it, where it named this as a later pull request.

## Verification
- Read against the code: the launcher takes a `release.json` with more fields; the key and `openssl` in the published 0.10.1 image can be read
  by the app's user.

## Files modified
- `docs/auto-update.md`, `docs/self-update.md`, `CHANGES/2026-12-19_docs-auto-update-plan.md`
