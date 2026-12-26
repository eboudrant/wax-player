# Many requests at once no longer wait for each other

## Intent
A page full of covers, or several pages and clients at once, could wait a second or more for nothing.
**Prompts summary:** review the code for faults and slow places, prove each one with a test or a figure, and fix it. Nothing that changes how it looks or works.

## Design
Each request comes over a connection of its own. Python's server lets 5 wait until they are taken; the next ones are dropped without a word, and on Linux they try
again a second later, then two. 128 may wait now, as is usual for a web server.

Measured in a Linux container, small requests sent at the same moment:

| at once | before: late by half a second or more | slowest | now: late | slowest |
|---|---|---|---|---|
| 24 | 16 | 1.4 s | 0 | under 0.1 s |
| 60 | 51 | 8.3 s | 0 | under 0.1 s |

On a Mac they are refused instead: 10 of 24 failed.

## Changes
- `server/handler.py`: `Server`, with `request_queue_size` 128. `server.py` uses it.

## Verification
- `tests/test_many_connections.py`: 60 connections to a server that takes none yet are all let in. With 5 it fails, on a Mac and on Linux.
- All the Python tests, ruff and bandit.

## Files modified
- `server.py`, `server/handler.py`
- `tests/test_many_connections.py` (new)
