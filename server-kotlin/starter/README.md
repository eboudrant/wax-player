# The starter: the program comes as an ordinary update

A draft: no release has it. The image of today (base-2026.1) has Python and the launcher, and the launcher starts `server.py`. In an update with the Kotlin server that file would be `server.py` of this folder: it unpacks the
program for its machine out of the signed update, looks whether it is exactly the one this version was released with, and lets it take its own place. Nothing in the image changes, and the way back is the launcher's.

| | |
|---|---|
| `server.py` | the starter. `PROGRAMS` is empty here; `make.py` writes each program's size, SHA-256 and oldest C library into it |
| `make.py` | puts an update's folder together: the web app and the data files of a release, the notices, both programs (xz), the starter. It wants the sums that two machines printed. `make_release.py` packs with it too |
| `programs.txt` | the programs that a release may carry, with their SHA-256. Empty so far: a release has the Python server. `tools/make_release.py --programs` takes only what is named here |
| `try_starter.py` | the whole way with today's launcher, without Docker and without root; `tools/proof.sh` runs it as the part `starter` |

- The launcher takes an archive of 20 MB at most, in every image there is. With both programs it is 18.4 MB; a release stops at 19.
- A program lies in a memory file, sealed, then its sum is looked at, then it starts. Where the system allows no such file: in a new folder of its own, which is gone before the start.
- `WAX_STARTER` tells the program what to start again after a restored backup: this file, so its sum is looked at again.
