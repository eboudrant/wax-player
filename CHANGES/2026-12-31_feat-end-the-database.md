# A way to end the database

## Intent
A program that runs the server inside itself (`server/start.py`) may delete the data folder while it goes on running.
Prompts summary: "a way to end the database: wait for who is using it, close the connection, let nobody open it again".

## Design
`database.close()` takes the lock, so it waits for who is using the database, and closes the one connection. The closed connection stays in
its place: whoever asks later gets `sqlite3.ProgrammingError` and no file is made again. `connect()` opens anew, as before.
The server as a program of its own does not call it: nothing changes there.

## Changes
- `server/database.py`: `close()`.
- `server/start.py`: its place at the end, in the description.

## Verification
- `tests/test_database_end.py`: closed twice, never opened, somebody at work meanwhile, a change not kept, opened anew.

## Files modified
- `server/database.py`, `server/start.py`, `tests/test_database_end.py`
