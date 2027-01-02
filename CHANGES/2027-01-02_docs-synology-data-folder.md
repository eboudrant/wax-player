# The Synology guide says what to do when Wax Player may not write in its data folder

## Intent
An administrator whose data folder is not in `docker` could follow the guide and still not get Wax Player to write. Asked for by the owner.

## Design
- Step 1: keep `wax-player-data` in `docker`; in another shared folder, the user's own Read/Write on that one.
- The error has a part of its own, with the clicks, and the words that the log shows.
- One sentence says why: Wax Player runs as the user, without its groups.

## Verification
- `tests/test_install_docs.py`. The names of DSM's buttons are not compared with a NAS yet.

## Files modified
- `docs/install-synology.md`, `demo/install.js`, the three skills
