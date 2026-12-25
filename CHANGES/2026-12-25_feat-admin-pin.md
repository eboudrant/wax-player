# Admins, with a PIN

## Intent
Only an admin has all the settings; everybody else keeps those of the ... menu.
**Prompts summary:** a concept of admin, with full settings for admins only and the overflow menu's settings for everyone else; yes to a PIN.

## Design
- Nothing changes until an admin sets a PIN of 4 to 12 digits (Settings > Profiles). The first profile is always an admin and can make others admins.
- A browser is asked for the PIN once: when an admin's profile is chosen there, or from Settings. "Ask again on this browser" undoes it.
- The server refuses, whatever the page shows. The list is of what everybody may do; any other change is an admin's, also one added later.
- Everybody keeps the music, likes, tags, the correction of albums, their theme, the text size, the sleep timer, a rescan, and waking a device.
- The PIN and what each device is given are kept as hashes in `data/admin.json`, in no backup. A page cannot read its own token (an HttpOnly cookie).
- After five wrong PINs there is a wait, longer each time, up to an hour; devices that know the PIN are not held up.
- Forgotten: delete `admin.json` in the data folder, on the machine wax-player runs on. Setting or changing the PIN is from the home network only.
- Another PIN: every other device is asked for it.
- It keeps settings from others in the house. Likes and history are not behind it.

## Changes
- `server/admins.py`, `POST /api/admin/unlock`, `/lock`, `/pin`; `admin` in the answers of `/api/status` and `/api/profiles`, and for each profile.
- Settings show who is no admin their Appearance page and how to get in. The "Check for updates" and "Profiles" menu items and the update cards are an admin's.
- The pretend server of the demo and the page tests does the same.
- The first launch's wizard is not for who may not finish it: they have the page.

## Verification
- `tests/test_admins.py`: each change the server knows is in one of the two lists, and refused or not; the cookie, the wait, another PIN, a broken file, cookies of other programs on the same machine.
- Page tests: the PIN set and asked for, the settings of who is no admin, a closed page opened by its address, the question that comes back.

## Files modified
- `server/admins.py`, `server/handler.py`, `server/profiles.py`, `server/settingslist.py`, `server/hello.py`
- `static/js/admins.js`, `profiles.js`, `settings.js`, `shortcuts.js`, `updates.js`, `static/index.html`, `static/styles.css`
- `demo/fake-api.js`, `shared/`, `tests/`, `CLAUDE.md`
