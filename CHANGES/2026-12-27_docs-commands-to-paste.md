# The README's commands can be pasted as they are

## Intent
**Prompts summary:** whoever pasted the README's block for an install from the source into a Mac's Terminal got an error at its first line.

## Design
- The Mac's shell (zsh) does not take `#` for a comment in what is typed or pasted: the words after it went to `brew` as names of programs, and those after a `;` ran as commands.
- So the words stand in the text, and the blocks hold commands only. What to install is a line for each system.

## Changes
- README: the install from the source, a new Base, the tests for whoever works on it.
- The install skill: playlists are in what a backup holds, as in the README.

## Verification
- The old block, and the new one, given to zsh as if pasted, with stand-ins for `brew`, `git` and `python3`: the old one failed, the new one ran each line as written.
- `tests/test_install_docs.py`, `ruff`. Not tried: Linux and Windows.

## Files modified
- `README.md`, `skills/install-wax-player/SKILL.md`
