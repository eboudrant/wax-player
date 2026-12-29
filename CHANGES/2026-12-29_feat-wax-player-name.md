# feat: the name people read is Wax Player

## Intent
Prompts summary: "Wax Player" is the name. Wherever people read it, it is written so; what machines use stays `wax-player`.

## Design
- **Changed:** the page (title, top bar, texts, messages), its name on the Home Screen, the server's messages that the page shows, the artist line on a device's own screen during its test and the timing of the meters, the demo, the component lab, the README, SECURITY.md, the guides, the forms for issues and the texts of the agent skills.
- **Not changed, as programs go by it:** the repository and its addresses, the Docker image, containers, volumes, folders and files, commands and what they print, `"app": "wax-player"` in `/api/hello` and in backups, the names of backups, the text of an invitation's code, the `User-Agent`, the folder "wax-player backups" on Google Drive (another name would start a second folder).
- **Shown, but left too:** the name in the home network's list of services ("wax-player on ..."), the launcher's messages (they come with the image, so with a new Base), the lines of the log.
- The notes of earlier versions and changes stay as they were written, and so do most documents for developers.

**What a user sees:** the new name after the update. An icon already on a Home Screen may keep its old name until it is added again.

## Changes
- `static/`, `demo/`, `server/` (texts only), `README.md`, `SECURITY.md`, `docs/`, `skills/`, `.claude-plugin/` (descriptions), `.github/ISSUE_TEMPLATE/`, `tools/device_reports.py` (what it answers under a report)

## Verification
- The Python and JavaScript tests, the page tests with new pictures
- The commands and the project's file in the guides are the same as before

## Files modified
- the files above, their tests, `tests/screenshots/`
