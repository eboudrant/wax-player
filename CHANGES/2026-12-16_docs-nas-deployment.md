# docs: the plan to move wax-player to the NAS, and to update it afterwards

## Intent
A stable version on the NAS while development goes on elsewhere, with a simple setup and little risk.

Prompts summary:
- "prepare for deployment on Synology NAS", "a doc in the PR's artifacts", "a simple setup, non risky", "a path forward for
  future updates, ex we have stable version running on NAS and we keep developing on this mac".

## Design
- The NAS runs a release pinned by number; `main` stays on the development computer, on another port with other data.
- First a trial with the browser as the player, then a switch, each with its way back.
- Three changes come before the install: accented names, a backup before a new version and a tested release, 0.9.0.

## Changes
- `docs/nas-deployment.md`: the plan. Also attached to the pull request as an artifact.

## Verification
- The move was rehearsed with the published image in a container without access to a streamer: see "What was tried" in the
  doc. Nothing was installed on a NAS.

## Files modified
- `docs/nas-deployment.md`
