# Every pull request has an artifact

## Intent
Whoever opens a pull request sees at once what it changes.
**Prompts summary:** all agents are to use artifacts in their pull requests; yes to writing the rule into the project.

## Design
- An artifact is one HTML page in the pull request's Artifacts tab, sent with `gh api`.
- It belongs to one commit: seen on earlier pull requests, whose tab was empty after a later push. The rule says to send it again.

## Changes
- `CLAUDE.md`, Conventions: the rule, the command, what may be shown.

## Verification
- The command, as written, made the artifact of this pull request.

## Files modified
- `CLAUDE.md`
