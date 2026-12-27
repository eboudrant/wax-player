# A client that comes from home to outside is let play

## Intent
A client that played at home and then came through the port for outside with the same id was refused: "too many of your browsers are playing". It had only one.
**Prompts summary:** repair what a client found with the released version.

## Design
- A client is a device under its id, and the player of that device was one for the whole server. The one made at home belongs to nobody, so somebody who signed
  in was rightly not given it, but nothing else either.
- Now it is a device of its own for each person who comes from outside, beside the one at home: `browser.udn_of(client, whose)`. Music, queue and "it has gone"
  of one place change nothing at the other. The queues' files were apart already, and keep their names.
- No request can name such a device: a client's id has no `@`, and one that says such a name is told that there is none, also at home with one queue for
  all. What is answered says the id as the client knows it (`browser.said`).
- What was set for the client at home (highest volume, meters) holds outside too, as it cannot be set there. Not levelling: it turns
  the volume of the client itself, which comes along, so it would be levelled twice.
- Each place has its own queue: none goes along. At home nothing takes over any more what was playing outside, nor the other way round. That too was so after each restart already.

## Changes
- `server/browser.py`: `udn_of`, `is_outside`, `register`. `server/renderers.py`: `said`, the settings of a device. `server/player.py`, `server/door.py`, `server/handler.py`: they ask by it.

## Verification
- Tests: one client at home, outside, and outside as somebody else, all playing, with a queue for each device and with one for all; a request from home that
  names a device outside. All the Python tests pass.

## Files modified
- `server/browser.py`, `server/renderers.py`, `server/levelling.py`, `server/player.py`, `server/door.py`, `server/handler.py`, `tests/test_outside.py`
