# The guide: a tunnel on another machine

## Intent
Some do not want their NAS to be reachable from the internet. A tunnel on another machine of the house can lead to it.
**Prompts summary:** I do not want the NAS on the internet: could a proxy on another computer, connected to a tunnel, use the server of the NAS? Plan it and build it, with security in mind.

## Design
- The tunnel leads to one port of the NAS, the one with the sign-in. The guide says what that protects and what it does not: wax-player itself still answers strangers with its sign-in page.
- A tunnel led by a file, of its own, so that one that runs there for something else is left as it is.
- The guide stays a draft: it now says what has been tried and what has not.

## Changes
- The part on Cloudflare Tunnel, the line on the firewall, the first lines.

## Verification
- A tunnel made with these commands and such a file led to a server, with the real sign-in, from a computer. The server was on the same machine, not on a NAS.

## Files modified
`docs/listen-from-outside.md`, `tests/test_outside_guide.py`
