# fix: the site is published at the first try

## Intent
Publishing the site failed for pull requests 116 and 121: "No artifacts named github-pages were found", though it was uploaded.

Prompts summary:
- "Yes, publish it" (the Synology guide's page).

## Design
- The deployment asked for the upload about half a second after it ended, before GitHub listed it. The two are separate jobs now,
  as in GitHub's own template: starting the second one takes a few seconds.

## Changes
- `.github/workflows/pages.yml`

## Verification
- The cause is read from the logs of the failed runs; a third run of the same commit passed.
- The new workflow only runs after the merge.

## Files modified
- `.github/workflows/pages.yml`
