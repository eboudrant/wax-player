# feat: a notice when a new version is out, and an update from the page on a Synology

## Intent
The owner asked: "could we have auto update from the app when deployed on Synology? If not, could we have a popup saying new
version available (in both cases actually)". The last piece before release 0.9.4.

Prompts summary:
- A "new version available" notice on every install: the server asks GitHub for the latest release about once a day, no personal
  data; a card in the page, dismissed per version; Settings shows the running and the latest version; an off switch; offline mode
  respected.
- On a Synology, an Update button without giving the container the Docker socket: a request file in the data folder, picked up by
  a DSM Task Scheduler script that validates the version strictly, changes the pinned number, pulls, restarts, and goes back if the
  new version does not answer. Without the task, no button: the notice says how to update by hand.
- Plan first (`docs/app-update.md`), with a static mock as a PR artifact, then the build after the owner's OK.

## Design
See `docs/app-update.md`. Status: plan, waiting for the owner's OK.

## Changes
- `docs/app-update.md`: the plan.

## Verification
- The mock (PR artifact) is HTML and CSS only, fake versions and dates.

## Files modified
- `docs/app-update.md` (new)
- `CHANGES/2026-12-18_feat-app-update.md` (new)
