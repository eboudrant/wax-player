# How to report a security problem

## Intent
Somebody who finds a weakness needs a private way to tell it, before more people install wax-player.
**Prompts summary:** a page that says how to report a security problem privately.

## Design
- GitHub's private reporting, and no mail address: the report, the answer and the correction stay in one place.
- No promised time, as one person answers. Only the newest version is corrected.
- That port 8780 has no sign-in is said there as a choice, so that nobody reports it as a find.
- The page only helps with "Private vulnerability reporting" turned on for the repository, so it is merged after that.

## Changes
- `SECURITY.md`, a line in the README's Help, and a link beside the issue forms.

## Verification
- The repository's setting asked through GitHub's API before the merge. The links opened after it.

## Files modified
`SECURITY.md`, `README.md`, `.github/ISSUE_TEMPLATE/config.yml`
