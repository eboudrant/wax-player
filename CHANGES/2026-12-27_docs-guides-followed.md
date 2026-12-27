# The guides, followed step by step

## Intent
**Prompts summary:** the public guides were followed against the code of 26.28 as somebody new would. Five things were missing.

## Design
Texts only, each said once, where somebody meets it.

## Changes
- From the source: Python is installed with `ffmpeg`, and its version is looked at first. The README says that this is the main branch, a little ahead of the last release.
- README: playlists are in "What it does" and in what a backup holds.
- Listening from outside: playlists are at home only for now. A lost phone: Remove is for the outside only, so the Wi-Fi password counts too.
- The install skill: which Python its service for Linux needs.

## Verification
- `tests/test_install_docs.py`, `tests/test_outside_guide.py`, `ruff`. Started from the source on a Mac, with 3.14 and with the 3.9.6 that comes with it.
- Not tried: Linux and Windows from the source, a real NAS.

## Files modified
- `README.md`, `docs/listen-from-outside.md`, `skills/install-wax-player/SKILL.md`
