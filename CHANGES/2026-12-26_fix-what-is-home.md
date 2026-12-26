# What is home is a list, and a change that failed leaves nothing behind

## Intent
Two small things found while reading the server again.
**Prompts summary:** a second reading of the code; correct what it finds.

## Design
- The addresses that count as home are named now: the ranges a home gives out itself, and those of a VPN such as Tailscale, as before. Every other address is another network.
- A change of the data that fails half way is taken back at once. Before, the next change of anybody could keep the first half: an album without its tags, for one.
  Only what began in the failed change is taken back. This is so for every change, in one place (`database.lock`).
- Half a character, as a client can cut one, is left out of a tag or a browser's name instead of failing.

## Changes
- `server/access.py`: `HOME`. `server/database.py`: `lock`. `server/userdata.py`, `server/browser.py`: what is no text is left out.

## Verification
- New tests, each seen to fail without its change. All the Python tests pass. The lock takes 0.2 microseconds.
- An older test looked a moment too early whether a place was given back, and failed once on GitHub: it waits now.

## Files modified
- `server/access.py`, `server/database.py`, `server/userdata.py`, `server/browser.py`, `tests/test_access.py`, `tests/test_requests.py`
