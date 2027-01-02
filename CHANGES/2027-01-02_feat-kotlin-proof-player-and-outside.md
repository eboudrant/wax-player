# The proof of the Kotlin server: a player with a standby, and the port for outside

## Intent
The tests that compare the server in Kotlin with Python's had gaps, named in `tools/refused.txt`: routes that both servers only ever refused, so that nothing of them
was compared. Prompts, in short: compare what needs a player with a standby and other sources, removing several albums at once, the test of a device, and podcasts
and albums at the port for outside; and let the debug access say what the server really is made with.

## Design
- `tools/devices.sh` starts `devices.py` in a container without a network. Each server has a fake player of its own, which speaks UPnP and StreamMagic and writes down what
  it is told: both servers have to say the same, in the same order. Its parts: `standby` (with volume and meters), `source` (a radio, its cover and its buttons), `remove`
  (albums that are there twice), `devicetest`, `calibration`.
- Each step that should be answered is red when both servers refuse it, and the other way round. What was asked for has to have happened: the player sleeps, the files
  are in the trash and none is lost.
- `feeds.sh` has one more section: the same podcasts and albums at the port for outside, for nobody, a device that was let in, somebody who signed in, and somebody who
  follows nothing. It also asks for the small copies of a track, which a FLAC of the sample music never had.
- In the debug access, `library` of the Kotlin server says `kotlin` and its version, where Python's server says `python`.

## Changes
- `tools/refused.txt`: what these tests cover now is no longer a gap.
- `tools/known.txt`: why the word `kotlin` has no line there.

## Verification
- Both tests were run on Linux, arm64, against the server as one program, beside Python's: `devices.sh` 0 differences in all five parts.
- **`feeds.sh` is red in one place, and stays so until the server is corrected:** the length of an episode that was not measured yet is `75.0` in `/api/player`, where Python
  says `75`.
- Not run again since the words in it were changed for this repository. The Kotlin tests run in the check of the pull request.

## Files modified
- New: `server-kotlin/tools/devices.py`, `server-kotlin/tools/devices.sh`
- `server-kotlin/tools/feeds.py`, `server-kotlin/tools/refused.txt`, `server-kotlin/tools/known.txt`
- `server-kotlin/server/src/main/kotlin/server/debugmcp.kt`, `server-kotlin/server/src/test/kotlin/test_debugmcp.kt`
