# An AI agent can look for a fault

## Intent
Prompts summary: "could we have a MCP in the server, default disabled, that would help debugging stuff?", "only on dev mode setup on the container base", "Yes, build it".

## Design
- `DEBUG_MCP=1` in the container's settings. Without it there is nothing: the address answers as any that is not there, and nothing in the page or the API names it.
- `POST /mcp` at home's port (JSON-RPC, one answer for one question, no line held open), straight and through no proxy, never from a page of another site, with a key from a file of its own
  in the data folder. The log says where that file is, never the key.
- Six tools, which only read: `log`, `now`, `episode`, `work`, `requests`, `library`. None takes a path, an address, a pattern or a command.
- What a browser's page last said of itself stands beside what the server wants of it, and a waveform that does not come says why: two questions that were hard to answer from outside.
- Titles, log lines and names come from files, feeds and devices: each on one line, cut short, without addresses, and called data. No person, no history, no secret.

## Changes
- New `server/debugmcp.py`; `episodewave.about`, `working`; `BrowserDevice.last`. A guide, `docs/debug-mcp.md`.

## Verification
- `tests/test_debugmcp.py`: off, without a key, with wrong ones, through a proxy, from another site; marked words in every secret, and none in any answer; the sums of all files of the data
  folder before and after every tool.

## Files modified
`server/debugmcp.py`, `server/config.py`, `server/handler.py`, `server/start.py`, `server/episodewave.py`, `server/browser.py`, `server/datafolder.py`, `docs/`, `CLAUDE.md`, `tests/`
