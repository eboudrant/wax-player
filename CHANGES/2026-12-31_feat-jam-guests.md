# A jam: the guests' way in, and their page

**Date:** 2026-12-31
**Type:** feat

## Intent
Prompts summary: a jam, where friends add songs to what plays at home, everybody in turn; guests may come in with a code, without being on a list.

This is the part for the guests. **It is shut**: the constant `jam.BUILT` stays False until the last part, and until then `/jam` is an address like any that is not there.

## Design
- Only at the port for outside, and only while there can be a jam. Under `/jam` nothing but a guest's pass is looked at, and a pass is looked at nowhere else: it opens nothing of what a person who signed in finds, and a sign-in is nothing there. Two short lists of their own say what answers.
- A code lets somebody in for 15 minutes, up to 10 guests. A wrong code, an old one and no jam at all get the same answer. The page takes the code out of the address at once and keeps it nowhere; the pass is a cookie that no script can read, for 6 hours at most.
- What a guest is told is made for guests, field by field: title, artist, a small cover, and who in the jam added it. No sound, path, album, like, device or other person of the house. A song and a cover have a random word for as long as the jam lasts, never the library's own number.
- What the host plays in private listening is "A song", a podcast is "A podcast".
- A guest searches by title, artist and album, adds up to 10 songs that wait, takes back their own, leaves, and skips when the host allows it: the song that plays and no other, once in 10 seconds for all together.
- A guest's song starts no music, but for one case: the jam's own queue came to its end less than 5 minutes ago, and nobody pressed Stop or Pause since.
- All guests together count as one person at the entrance, so the house always has room. How often one may search, add and take back has a limit, and all of them together have one: 4 changes of the queue a second. After the first 10 guests a new one can come in every 3 seconds.
- What plays is looked at once a second at most, however many guests there are, and nobody waits for a slow device. A Pause or Stop at home is always stronger than a guest's song or skip.
- Before anything is typed the page shows four songs by chance, the same ones for a minute, none that plays or waits already.
- The page is small and its own: it loads nothing of the app, only its one script may run there, and names and titles are written as text only.
- The log says that somebody joined, not who, and nothing that was searched.

## Changes
- `server/guests.py` and `static/guest/`, new. `server/door.py`: the two lists and the answers under `/jam`; errors there have a limit of lines a minute in the log, all of them now.
- `server/jam.py`: the code is looked at before anything that could take long, and once more after it. `server/player.py`: `guest_skips`, `private_for`, what happens after the end of a jam's queue, and that Pause or Stop is the last word against any press of a guest.

## Verification
- `tests/test_jam_guests.py`: a pass at every address of the app, whoever is signed in at the guests' addresses, all methods and odd paths; the switch, the constant and the way in turned off; old codes, other websites, wrong and large bodies; what is in each answer and what is not; limits; private listening; the end, being sent away, leaving; the log.
- `tests/screenshots/guest.spec.js`: the page on a phone and a desktop with a pretend jam: coming in, search, add, take back, skip, a lost connection, the end, odd names, large text on the smallest phone.
- Tried in a browser over https against the entrance itself with invented music.
- Not here yet: the sentence on the sign-in page, the guide and the demo. They come with the part that opens it, after a trial.

## Files modified
- `server/guests.py`, `server/door.py`, `server/jam.py`, `server/player.py`, `server/handler.py`, `static/guest/`, `tests/test_jam_guests.py`, `tests/test_jam.py`, `tests/test_outside.py`, `tests/screenshots/guest.spec.js`, `.github/workflows/ci.yml`, `CLAUDE.md`
