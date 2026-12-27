# Playlists: the server keeps them

## Intent
There is a queue for each player, likes and tags, but no playlists. This is the first step: the server stores them, answers them and changes them. Nothing of it is on the page yet.
**Prompts summary:** we need playlists. Each person's own, seen by that profile only, no sharing for now. A deleted one can be brought back for 30 days.

## Design
- **Two new tables in `user.db`**, so they are in every backup. An older version of wax-player leaves them alone. What
  is moved while it runs is found again by this one, for a year; but it does not know that a profile with nothing but playlists has something in it.
- **A line names its track by path, as a like does.** What follows a like follows it too: a folder renamed or moved, a duplicate copy that goes away, accents spelled the other way.
- **A track that is gone from the disk keeps its line**, with the title, artist, album and length it had. When the file is back, so is the track.
- **A change says what is done, not how the playlist looks afterwards**: add these after line 12, take out line 7. Two pages that change the same playlist keep each other's work, and nobody
  is asked which one is right. A line has a number of its own, so a track can be in a playlist twice.
- **Taken away is not gone at once:** a line can be put back at its place for an hour, a playlist for 30 days. Who needs the room
  can delete a deleted one for good; nothing else does before that. It is still in the backups made before.
- A request can carry a mark made by chance. Sent twice, as its answer was lost, it counts once.
- **Seen by its own profile only**; for any other it is not there. At home, without a sign-in, that is order and not a lock, as with the likes. No PIN is needed.
- At the port for outside the new addresses are closed, as every new one until it is written down there.
- A profile can have 500 playlists and 50,000 tracks in all of them together. What goes over is refused whole, never cut off.
- A profile with a playlist, also a deleted one, has something in it: it cannot be removed.

To come: playing them, the page, the shapes in `shared/api.json` and the demo, and the name in `can` of `/api/hello`, which tells a client that all of it is there.

**Known, and older than this:** files of an album that are numbered anew take each other's names (02 becomes 03, 03 becomes 04). A like then stays with the name, not with the music, and
so does a line of a playlist. That is a change of its own, before playlists are in a release.

## Changes
- `server/playlists.py`: the tables, reading, changing. Its first lines describe the requests.
- `server/handler.py`: `/api/playlists`; `server/admins.py`: everybody may; `server/profiles.py`: a profile that has one stays.
- `server/userdata.py`, `server/spelling.py`, `server/moved.py`, `server/scanner.py`: the lines follow their tracks.

## Verification
- 30 tests, among them 300 changes by chance compared with a plain list, two that change it at the same time, limits, another profile, a request sent twice, a backup.
- The tests of moved folders and of accents have a playlist too, and the test that every query names its profile looks at the table of playlists.
- All the Python tests.
- With an invented library of 40,000 tracks on a Mac, a playlist of 5000: made in 41 ms, read in 17, one track moved in 25, added at the end in 3. Not tried on a NAS.

## Files modified
- `server/playlists.py` (new), `server/admins.py`, `server/database.py`, `server/handler.py`, `server/moved.py`, `server/profiles.py`, `server/scanner.py`, `server/spelling.py`, `server/userdata.py`
- `demo/fake-api.js` (one message), `tests/test_playlists.py` (new), `tests/test_admins.py`, `tests/test_moved.py`, `tests/test_profiles.py`, `tests/test_spelling.py`
