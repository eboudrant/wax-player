# A new, empty data folder that its owner may not write in is set to its owner

## Intent
On a Synology a folder in a shared folder that a person made can refuse the very user who made it, and Wax Player could not begin there. Asked for by the owner.

## Design
- At the container's start, in `docker-entrypoint.sh`, and only when all of this holds: the data folder is empty (DSM's own `@eaDir` does not count), the server's user owns it,
  and that user is refused by permission, tried by really writing.
- Then `chmod 700` on this one folder, which takes DSM's own list of permissions away. The log says so, and where to give other permissions again.
- A folder that was somebody else's, as `PUID` names another user than made it, is given back to them with its permissions as they were.
- A folder with anything in it, or one that works, is never touched. When it does not help, the server says what to do and waits, as before.
- It is in the image, so it is for new installs. The Base keeps its name: a server that runs already needs nothing of it.

## Verification
- `tests/docker-smoke.sh`: empty, with something in it, one that works, one that is read-only, somebody else's at two starts, a link, and one where chmod does not help.
- Not yet tried on a Synology. That has to be done before this is merged.

## Files modified
- `docker-entrypoint.sh`, `server-kotlin/docker/docker-entrypoint.sh`, `launcher/runtime.json`, `tests/docker-smoke.sh`, `docs/self-update.md`, `CLAUDE.md`
