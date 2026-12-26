# An agent for the server and the web page

## Intent
**Prompts summary:** "a dedicated session for the server and the web page, that works with the other specialists", and a file so that any session can call it.

## Design
- One agent file, `.claude/agents/server-web.md`. `CLAUDE.md` stays the place for what each file does and how a change is made: the agent file says where to start,
  what the owner decided, and the places that are easily forgotten when one thing is added.
- Its recipe to try a change makes three invented tracks and starts a server of its own beside the one in use: another port, a new data folder, no real device.
- The first recipe showed an empty library. Not `--offline`: the tracks were seconds old when the first scan saw them, and a file less than 10 seconds old is left
  alone, as its copy may still be going on. The recipe gives them an older date.

## Changes
- `.claude/agents/server-web.md`, new.

## Verification
- The recipe, taken from the file and run as it is: the album is there 3 seconds after the start, complete, with no setup wizard, and "This browser" is the only
  device in the picker. Without the older date: an empty list for more than 8 seconds, then the album by itself.
- The files, functions and lists that it names were looked up in the code.
- With the port taken by another server, the recipe says so and does not show that server's album.
- An agent that did not write it reviewed it: the places that go with a `POST`, a setting and a table in `user.db` were corrected.
- The Python and JavaScript tests, ruff and bandit.

## Files modified
- `.claude/agents/server-web.md`
