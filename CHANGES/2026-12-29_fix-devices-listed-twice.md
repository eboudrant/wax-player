# fix: a device is not listed twice, and those not used for 30 days can be removed at once

## Intent
Prompts summary: "I see a lot of duplicate devices in the settings", after the same device was invited once with the square code and once with the 8 digits; then "we should just detect inactive devices in the settings and propose to clean, after 30 days".

## Design
- A device that takes its invitation at home is in the list as "Waits for its first time outside". Invited once more before that, it stood there twice, for up to 30 days: the server answered its sign-out with "try again", and kept the line. Now `POST /auth/out` at the port for outside takes that line away. It is the one thing such a device can do there: everything else is answered as before, and its invitation is good for nobody afterwards. A client has to send it for the invitation that it replaces.
- Settings > Wax Everywhere says above the list how many browsers and devices were not used away from home for 30 days or more, and offers to remove them. Nothing goes by itself: the question names them with the day of their last use (the twelve used last, and how many more).
- Use at home is not known, as nothing says there who it is. The question says that, and what it takes to come back. One that still waits for its first time outside has its own end and is not among them.
- The server looks again whether each is idle still when the answer comes, and finds nobody idle while its clock is behind a use that was noted already.
- Nothing new is stored, nobody new gets in.

## Changes
- `server/invitation.py`: `give_up`, `mark_idle`, `remove_idle`; `server/door.py`: the first is asked for a sign-out only, when the key is not let in
- `server/handler.py`: `idle` for each line of `/api/outside`, `POST /api/outside/idle/remove`
- `static/js/outside.js`: the line above the list; `static/js/settings.js`: words for "Find a setting"
- `docs/listen-from-outside.md`

## Verification
- `tests/test_invitation.py`: invited twice, the first line goes and the second comes in; every other path stays closed; a sign-out that could not be written down is not said to be done; one that comes in at the same moment; after its 30 days; 29.9 and 30.1 days; only those that were named and are idle still; a wrong clock; a full disk.
- `tests/screenshots/views.spec.js`: the line, the question, no and yes, one that was used meanwhile.

## Files modified
- the files above, `tests/test_admins.py`
