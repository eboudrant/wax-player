# feat: one safe way to fetch an address that somebody typed

**Date:** 2026-12-29
**Type:** feat

## Intent
Prompts summary: podcasts, first piece. A person pastes the address of a podcast, and the server goes there from inside the home network.

## Design
`server/outward.py` is the only code that may do that, and nothing uses it yet. It asks by https at port 443 only, looks the name up once, takes only public IPv4
addresses, calls the very address it looked at, and lets TLS check the name. Each redirect goes the same way from the beginning, five at most. Sizes, unpacked too,
the whole time and silence have limits, and only a few run at once. Errors have a few words of our own and never the address, which may hold a personal key.

## Changes
- `server/outward.py`: new
- `tests/test_outward.py`: new, against a pretend internet on this machine

## Verification
- 30 tests: addresses at home in every way to write one, a name that answers otherwise the second time, redirects, a small packed answer that becomes 200 MB, a byte now and then

## Files modified
- `server/outward.py`, `tests/test_outward.py`, `CLAUDE.md`
