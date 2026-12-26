# Listening from outside

## Intent
The fourth step towards wax-player from outside: whoever is signed in finds the music there, and plays it in the browser they are in.
**Prompts summary:** build the sign-in for outside in small steps, each off until the last one is there. No settings from outside, and devices at home are not played from there.

## Design
- **What there is:** the library, search, likes, tags, history and stats of their own profile, covers, music. Everything else is closed, also what is added later, until
  it is written on the list in `server/door.py`.
- **They play in their own browser**, whatever device a request names. Another person's browser, or one at home, is not theirs to hear or to stop.
- **Nothing of the house is told:** no folder's place on the disk, no device, no other person. An error says only that there was one.
- **Home comes first.** What reads a lot of the library is made for one visitor at a time, since home reads it through the same door: what a
  client tells later as well.
- **Home's port is for home.** Once outside has a port of its own, the name that leads there, and names nobody gave, do not open home's port any more: an old
  proxy may not say who asks. A name used at home over https goes into `ALLOWED_HOSTS` then. The switch does not turn on from a page opened by
  a name that would no longer open it, and says what to do.
- **Little is kept of strangers:** 32 KB of a request's headers, and 60 lines a minute in the log.
- **A queue is its person's,** also after a restart, and the last ten browsers of each keep theirs.
- **A share for each:** so many answers, tracks, copies and browsers at once for each person, a limit for those who are not known yet, and a request that takes too long to
  arrive is cut. Home keeps its own port, and its connections.
- **The page is the same**, without what is for home only: settings, devices, editing, covers to choose, incognito (one setting for every device of a profile). The round letter says who is signed in, and signs out. Signed out elsewhere, the
  page leads to the sign-in.
- **Still off** (`OUTSIDE=1`, in no guide).

## Changes
- `server/door.py`: the list, what each answer leaves out, the shares. `server/handler.py`: the places where the two ports differ, as small functions.
- `server/player.py`, `server/smaller.py`, `server/outbox.py`: whose a browser, a copy or a line is.
- The page: `OUTSIDE` in `static/js/api.js`, `data-home` in the page, the menu of the round letter.

## Verification
- `tests/test_outside.py`: every address the server knows is asked for from outside, and the answers are searched for folders, devices and other people; who may play where; the shares.
- With what came to `main` meanwhile: an admin who signs in from outside is a listener there, also when the first profile is an admin no longer; the outline of a file
  that is fetched is made on outside's share.
- With 60,000 invented tracks and 40 heavy requests at once from outside, home waited 0.7 s at most (0.4 s with one).
- Page tests, and by hand with a real server, invented music and a pretend Google: in, playing, taken off the list in the middle of a track, refused, in again, out.
- Not tried with Google itself, behind a real proxy, nor on a phone away from home.

## Files modified
- `server/door.py`, `server/handler.py`, `server/player.py`, `server/smaller.py`, `server/outbox.py`, `static/index.html`, `static/styles.css`, `static/js/`, `tests/`, `CLAUDE.md`
