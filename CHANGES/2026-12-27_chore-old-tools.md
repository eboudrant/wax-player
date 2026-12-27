# The first two tools are gone

## Intent
`tools/spike_evo.py` and `tools/play_album.py` answered the first question of all: can a server of our own play on the streamer? wax-player does that itself since then.
**Prompts summary:** take out what nobody uses any more.

## Design
- Both tools, their test and two packages that only they needed are gone. The tests' pretend renderer stays, and with it `aiohttp`.
- What they found out stays in `docs/PLAN.md`, and git keeps the tools: `git log -- tools/spike_evo.py`.

## Changes
- Gone: `tools/spike_evo.py`, `tools/play_album.py`, `tests/test_spike_e2e.py`. Changed: `requirements.txt`, `pyproject.toml`, `docs/PLAN.md`

## Verification
- All the Python tests. The player's own tests with the pretend renderer run in the checks.
- `CLAUDE.md` still names the tools in three places: left for the owner.

## Files modified
- the files above
