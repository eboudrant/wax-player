#!/usr/bin/env bash
# proof.sh PROGRAM [TESTS]   is this program the server? On any Linux, with no other machine within reach.
#   It goes into a network of its own that ends at this machine, and proves that (tools/shut.py). If it cannot, it ends with 1 and nothing was started.
#   Then, beside Python's server of the same commit (python3 server.py, in the folder above):
#     cases    base's own cases, as the program TESTS (else `tests` beside PROGRAM; `linux.sh build` makes both)
#     start    an empty data folder: first answer, scan, second start, end
#     pair     raw requests and made-up paths (tools/pair.py; SHARE=2/8 is the part of the second of eight machines, and never the whole proof: exit code 3)
#     both     the same steps to both (both.py)
#     jam, device, crowd, episodes   both.py's longer steps, each by itself
#     restore  a backup of one restored in the other (tools/restore.py)
#     memory   many connections under a limit (tools/memory.py; LIMIT=512 MB)
#     resets   500 connections to each port that are gone at once: none of them stays open (tools/resets.py)
#     nolog    its output on a pipe whose reader goes away, and on a full disk: it goes on answering (tools/nolog.py)
#     launcher Python's own tests of the launcher, on the program `launcher-try` beside PROGRAM
#     starter  today's launcher in Python brings PROGRAM as an update, and goes back (starter/try_starter.py)
#   At its end a line for each, and the program's SHA-256. Exit code 0: nothing differs but what tools/known.txt names. A part that is missing is red.
#   With pair to episodes together it also says whether all came that tools/new.txt names, and which routes both servers only ever refused (tools/refused.txt).
#   PARTS="cases start" asks for these only. PROOF_WORK: a folder that is kept, for the invented music. Needs python3 (3.12), ffmpeg, openssl.
HERE=$(cd "$(dirname "$0")" && pwd); [ -n "$1" ] || { sed -n '2,18p' "$0"; exit 2; }
exec python3 -I "$HERE/shut.py" python3 -B "$HERE/proof.py" "$@"
