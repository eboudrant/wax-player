# The server's start in parts

## Intent
Prompts summary: split the start into what is started and who listens, so that another Python program can run the server inside itself. It should
also start where Python has no `ssl`, and the one way out to the internet should then be able to use another program's https.

## Design
- For people who run Wax Player nothing changes: the same parts start in the same order.
- `server/start.py` holds the parts. `data()` opens the databases, `begin()` starts what runs by itself (all, or the named ones), `answer(line)`
  answers one request on a given socket, `end()` keeps the places. `server.py` keeps what a program of its own needs: options, signals, the look
  for ffmpeg, the ports.
- Inside another program nothing waits for a folder in a loop, and no backup is restored, as that would start the program again. Without ffmpeg
  no waveforms are made, and nothing is fetched for them.
- Without `ssl` all modules load. What needs it says so: a PIN cannot be kept (it needs OpenSSL), the outside address cannot be checked.
- `outward.lines_by(make)`: another program makes the secured line, and only that. Which addresses may be called, the lookup, redirects, limits and
  time stay in `outward.py`. The line goes to the very address that was looked at, with the certificate checked against the name. It can be
  said once. Nothing in the server uses it, and a test holds that.
- Inside another program the port for outside never opens, and a PIN that came with the data keeps shut what is an admin's.

## Changes
- New `server/start.py`; `server.py` uses it.
- `outward.py`, `outsidecheck.py`, `admins.py`, `signin.py`, `backup.py`: as above.

## Verification
- `tests/test_start.py`: the server in a program without `ssl`, `resource`, `fcntl` and OpenSSL answers requests without a port, and starts no
  program, opens no port and takes no signal. Each thing that runs by itself is a part.
- `tests/test_outward.py`: every rule for addresses, redirects, sizes and time runs a second time over lines made by another program.
- The tests of the start, the stop, backups, the PIN and the data folder.

## Files modified
`server.py`, `server/start.py`, `server/outward.py`, `server/outsidecheck.py`, `server/admins.py`, `server/backup.py`, `server/signin.py`, `server/invitation.py`, `CLAUDE.md`,
`tests/test_start.py`, `tests/test_outward.py`, `tests/test_datafolder.py`, `tests/test_appearance.py`, `tests/docker-update-smoke.sh`
