# An episode of a podcast is passed on from its publisher

## Intent
The third step to podcasts on the server: a player can fetch an episode from this server, as it does a track. Nothing starts one yet, and the page shows
nothing of podcasts: playing, the place where one stopped and the page come next.

Prompts summary: podcasts, one step after the other, with an invented podcast only.

## Design
- An episode has a number of its own kind, above every track's. `/media/<number>` is for players, `/api/files/<number>` for clients, both with parts.
- The bytes come from the publisher through `server/outward.py` and go on at once. Nothing of them is kept, and no program ever gets them or the address.
- What comes back is looked at: the part that was asked for, of a file of the same size and version, and music by its first bytes. It goes out under a type and a
  version of our own.
- A player that is paused for half a minute keeps its line to us, but gives its place at the publisher back. The file is opened again at the same byte.
- A publisher that hangs up is asked again, but not for ever.
- Two files are not put together: the answer is cut short and the player asks anew. Where the publisher gives no version that can be relied on, the bytes
  before the place have to be the same.
- Whatever a player asks for, the first 12 bytes are looked at: some players begin with two bytes.
- What is looked at before anything goes on has one end for all of it, so a slow publisher keeps no place. One that cannot be had is left alone for ten seconds.
- Away from home only for who follows the podcast, and one place is always left for home.
- What the server fetches for podcasts has a name of its own (`User-Agent`), which its port for outside refuses: it never talks to itself.

## Verification
- `python3 tools/run_tests.py podcast outward`: a pretend internet with its own certificate, an invented podcast.
- Not tried with a real podcast, nor with a real device.

## Files modified
- `server/podcastrelay.py` (new), `server/podcasts.py`, `server/outward.py`, `server/handler.py`, `server/door.py`, `server/upnp/didl.py`, `CLAUDE.md`
- `tests/test_podcastrelay.py` (new), `tests/test_outward.py`
