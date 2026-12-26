# The outline of a track is ready for a client that keeps it

## Intent
A client that fetches a track, to keep or to play it, asks for its outline (the waveform of the seek bar) a moment later, and then waited until it was made.
**Prompts summary:** fixing the waveform: it should be prepared on the server too.

## Design
- **As soon as a client asks for a file** (`/api/files/<id>`), or for its smaller copy, before that copy is made, the server puts the outline on a list and makes it in the background.
- **One after the other:** two outlines or levels are made at once at most, and these take one of the two places, also when a client fetches a whole album.
- **Each track once,** however often its file is asked for: a part of it, or again after "not ready yet". One of which no outline can be made is not tried again; after a full disk or a share that was away it is.
- **Home first,** then what is asked for from outside, also while somebody there waits for an outline. At most 500 tracks wait for each: any other is made when its outline is asked for, as before.
- Nothing with `WAVEFORM=0`. Network players fetch elsewhere (`/media`) and nothing changes for them.

## Changes
- `server/waveform.py`: `soon`. `server/handler.py` calls it where a file is sent.

## Verification
- `tests/test_waveform.py`, `tests/test_files.py`, `tests/test_smaller.py`; each new line taken out was noticed.
- A real server and an invented album of 12 tracks of 4 minutes, fetched all at once on a Mac: once a copy was there, its outline came in 0.002 s, before in 0.2 to 0.5 s.
  The whole album took 12.3 s, before 11.5 s. Not measured on a NAS.

## Files modified
- `server/waveform.py`, `server/handler.py`, `tests/test_waveform.py`, `tests/test_files.py`, `tests/test_smaller.py`, `tests/test_access.py`
