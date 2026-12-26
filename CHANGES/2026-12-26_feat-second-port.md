# A second port, for outside, that lets nobody in yet

## Intent
wax-player will be reached from outside with a sign-in. This is the first of several steps: a port of its own, where nothing answers without one.
**Prompts summary:** build the sign-in for outside in small steps, each off until the last one is there.

## Design
- **Two ports.** 8780 stays home's, as it is. The second one, 8782, asks everybody, from home too: which port somebody came through is known for sure.
- **Refused by default.** One check comes before a route is looked for, and for every method. Two lists say what answers: without a sign-in, and with one. Both
  are empty now. A function that is added later is closed there until somebody writes it down.
- Headers of wax-player's own are dropped there, but for the two that say which browser asks and which device it means.
- While the second port is wanted, also when it could not be opened, 8780 refuses a request that shows it comes from outside.
- **Off:** it opens only with `OUTSIDE=1`, which is in no guide, since nobody can sign in yet. Without it nothing changes, and a slip in
  the port's number never keeps home from starting.

## Changes
- `server/door.py`: the port and its check. `server/config.py`: `OUTSIDE`, `OUTSIDE_PORT`. `server/access.py`, `server/handler.py`: the refusal on 8780.
- `server.py`: opens and closes it.

## Verification
- `tests/test_door.py` asks for every address the handler names, with every method, and shows that no route is looked for. Odd addresses, invented headers and
  two requests on one line too. The log repeats nothing as it was sent. All the Python tests pass.

## Files modified
- `server/door.py` (new), `server/access.py`, `server/config.py`, `server/handler.py`, `server.py`, `tests/test_door.py` (new), `CLAUDE.md`
