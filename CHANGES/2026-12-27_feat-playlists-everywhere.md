# Playlists away from home

## Intent
**Prompts summary:** playlists have to work everywhere, not only at home.

## Design
- What answers at home answers at the port for outside too, for whoever is signed in and for the playlists of their own profile only. No new address, table or stored value.
- A playlist of somebody else, a deleted one and one that never was get the same "not found". Without a sign-in there is no answer but "sign in first".
- Outside there are limits of their own: 64 KB for a request, so many tracks come in parts; reading and changing go in turn; a playlist of more than 20,000 tracks does not
  go into a queue, and is counted before it is read.
- `playlists` is now in what the server says it can do (`/api/hello`) outside as well, for who is signed in.

## Changes
- `server/door.py`: the addresses, one by one, and the turns; the log does not say which playlist. `server/playlists.py`: `to_play` counts first. `server/handler.py`: the size.
- The page: the Playlists tab, "Add to a playlist" and "Save as a playlist" show outside too. There a long queue is saved in parts of 4,000 tracks; when one is
  refused, Save goes on where it stopped.
- Settings > Wax Everywhere says that people with the same profile share its likes, history and playlists.
- README, `docs/listen-from-outside.md` and `shared/README.md`: no longer at home only; what a lost phone can do.

## Verification
- `tests/test_outside.py`: every address as its owner, as another person, as a device that was let in, without a sign-in, after signing out and from another website; the size, the
  turns, nothing of the house in an answer or of a playlist in the log.
- `tests/screenshots/views.spec.js`: the tab, the menu, and a queue of 9,000 tracks saved in parts, one of which is refused.
- Not tried through a real proxy.

## Files modified
- `server/door.py`, `server/handler.py`, `server/hello.py`, `server/playlists.py`, `static/index.html`, `static/js/browse.js`, `static/js/outside.js`, `static/js/player.js`,
  `static/js/playlists.js`, `static/js/router.js`, `README.md`, `docs/listen-from-outside.md`, `shared/README.md`, `tests/test_outside.py`, `tests/test_devicetest.py`, `tests/screenshots/views.spec.js`
