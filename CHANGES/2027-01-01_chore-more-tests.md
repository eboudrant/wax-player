# More tests of the server, and a coverage tool

## Intent
**Prompts summary:** make sure that the server's tests cover it well, line by line and decision by decision.

## Design
- `tools/covered.py` runs the tests and tells which lines of the server ran, and which decisions (`if`, `and`, `or`, `while`) were seen both ways. Standard library only, Python 3.14 or newer:
  it listens with `sys.monitoring`, also in a server that a test starts as a program of its own, and costs next to no time (85 seconds for all tests, 84 without it). It is for a person at work; no check in the workflows asks for it.
- A test was kept only if it would fail were the line wrong. For the player, 275 of the decisions were turned round one by one: a test notices 254, and for the other 21 both answers lead to the same.

## Changes
- New files: `test_handler`, `test_server`, `test_launch`, `test_art`, `test_loudness`, `test_renderers`, `test_ssdp`, `test_streammagic`, `test_config`, `test_player_decisions`, `test_player_decisions_house`. More tests in most of the others.
- `tests/fake_services.py`: a fake internet service for the tests of the code that calls one. The address, where an answer leads and its size are looked at by the server's own code.
- `tools/run_tests.py`: a folder in `TESTS_PATH` stands first where Python looks for its modules. Nothing else of it changed.
- No change of the server.

## Verification
- The numbers are of release 27.5.0. With 27.6.0 only the tests of what it changed ran again, and they pass.
- Tests: 2,733 before, 3,998 with these. They pass; one is skipped with this ffmpeg.
- Line coverage of the server: 95.3 % at release 27.3.0, 99.7 % with these (24,526 of 24,596). Branch coverage: 85.7 % then, 97.0 % with these (15,778 of 16,268).
- Time, eight at a time on a Mac: 74 and 75 seconds before, 84 and 85 with these, so 10 seconds more.
- The whole run was made with outbound network access blocked. 22 tests of `test_outward` and one of `test_meters` cannot run like that, before and now: these files ran once more by themselves, and the numbers have both.

## Files modified
`tests/`, `tools/covered.py`, `tools/covering/sitecustomize.py`, `tools/run_tests.py`
