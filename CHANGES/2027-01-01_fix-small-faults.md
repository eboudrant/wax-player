# Small faults

## Intent
Prompts summary: some small faults that a reading of the server found, each corrected with a test.

## Changes
- Who signs out from outside while the server cannot write it down is told so, and not only "server error".
- An empty header in an announcement of a player has no value, instead of the next line.
- A page that says the end of an episode which was over already no longer ends in an error.
- A number that no album can have is a 404, not a 500.
- The name of the catalog is known before the catalog is out: a client that asks again at once has it. This made a test fail now and then.
- An episode's waveform that is being made is looked at once, and not twice while it may end.

## Verification
- A test for each but the last, which no test can time.

## Files modified
`server/door.py`, `server/upnp/ssdp.py`, `server/player.py`, `server/handler.py`, `server/episodewave.py`, `tests/`
