# A strict firewall can hide a player

## Intent
A reader of the guides saw in the code that UDP 1900 alone may not be enough behind a strict firewall.

## Design
- The server asks from a port that the system chooses, and a player answers to that one. A firewall that does not count this as an answer drops it.

## Changes
- `docs/players.md` says what to allow when a player still does not show up.

## Verification
- Read in `server/upnp/ssdp.py` (`msearch`). Not tested behind such a firewall.

## Files modified
- `docs/players.md`
