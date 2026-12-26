# The first profile may stop being an admin

## Intent
The first profile was always an admin. In a home where it belongs to somebody else than the person who looks after wax-player, that could not be changed.
**Prompts summary:** the wrong profile is admin, how to change it; then yes to letting the first one give it up, as long as one admin is left.

## Design
- **One admin always stays,** whoever it is. The only one cannot be unticked nor removed: its box is closed, and says to make somebody else an admin first.
- **Before there is a PIN too:** with several profiles, the box shows in Settings > Profiles, and the list says who is an admin. Until there is a PIN anyone can change every
  setting, so this gives nobody anything new, and the right person can set the first PIN.
- **Nothing changes by itself:** the first profile stays an admin until somebody unticks it. Whoever cannot set a PIN reads who can.
- A profile that is no admin is chosen without the PIN, the first one too.
- Requests that name no profile are the first one's, as before: with a PIN, they change settings only while that one is an admin.
  The page's folders, the download of a backup and the wait after a restore named nobody: they say who asks now.
- Another name or colour no longer sends the box along when nobody touched it, so it cannot undo what another page changed.
- A version before this one makes the first profile an admin again when it starts.

## Changes
- `server/profiles.py`: `_another_admin`; a start makes the first profile an admin only when nobody is one.
- `static/js/profiles.js`, `admins.js`, `settings.js`, `setup.js`, `backup.js`, `demo/fake-api.js`.

## Verification
- `tests/test_admins.py`: handed over before a PIN and with one, the last one refused, the same after a start, none at all in a file changed by hand; each change the page asks for names a profile.
- Page tests and `tests/demo.test.js`; by hand with a real server and two invented profiles: handed over, PIN set by the new admin, the first one chosen without it.

## Files modified
- `server/profiles.py`, `server/admins.py`, `static/js/`, `demo/fake-api.js`, `tests/`, `CLAUDE.md`
