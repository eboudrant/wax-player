# Home always keeps its share, and shorter waits behind a proxy

## Intent
wax-player is also used through a private network or a tunnel. What happens there should never get in the way at home.
**Prompts summary:** look at how wax-player behaves behind a proxy, and fix the small things.

## Design
- The address a connection comes from counts like the one a proxy names, so both are treated alike (`access.came_from`).
- Live events, music files and players of browsers: requests from another network have a part of the places, home always has the rest.
- An answer that nobody takes there ends after ten minutes. At home nothing changes: a paused player reads on later.
- The wait after wrong PINs is counted apart for home and for the rest.
- The size of the history, a device's highest volume and the list of backups: from home only, as the other settings of this kind.
- A smaller copy that is not ready is answered after 50 seconds instead of 90, since many proxies end a request after 60. The client asks again, as before.

This is no sign-in: port 8780 still never belongs on the internet.

## Changes
- `server/access.py`: `came_from`, `Share`. `server/handler.py`, `server/admins.py`, `server/player.py`, `server/gdrive.py`, `server/smaller.py`.
- `server/settingslist.json`: two settings say that they are changed from home only.
- `static/js/settings.js`: two settings show the server's own words when they could not be changed.

## Verification
- New tests for each point. All the Python and quick page tests pass.
- Not tried with a real proxy.

## Files modified
- `server/access.py`, `server/admins.py`, `server/gdrive.py`, `server/handler.py`, `server/player.py`, `server/settingslist.json`, `server/smaller.py`,
  `static/js/settings.js`, `README.md`
- `tests/test_access.py`, `tests/test_admins.py`, `tests/test_settingslist.py`, `tests/test_zones.py`
