# An AI agent can look for a fault

## Intent
Prompts summary: "could we have a MCP in the server, default disabled, that would help debugging stuff?", "only on dev mode setup on the container base", "Yes, build it", "read only ... I would allow AI agent to update the version".

## Design
- `DEBUG_MCP=1` in the container's settings. Without it there is nothing: the address answers as any that is not there, and nothing in the page or the API names it.
- `POST /mcp` at home's port (JSON-RPC, one answer for one question, no line held open), straight and through no proxy, never from a page of another site, with a key from a file of its own
  in the data folder. The log says where that file is, never the key.
- One tool more with `DEBUG_MCP=update`, and for a key of its own: `update` installs the latest release, which has to be named, through the gate of the nightly update (signed, no large change,
  a day old or urgent, nothing that plays or works), once for each version, which is kept on the disk. Settings > Updates says that it came this way.
- Six tools, which only read: `log`, `now`, `episode`, `work`, `requests`, `library`. None takes a path, an address, a pattern or a command.
- What a browser's page last said of itself stands beside what the server wants of it, and a waveform that does not come says why: two questions that were hard to answer from outside.
- Titles, log lines and names come from files, feeds and devices: each on one line, cut short, without addresses, and called data. No person, no history, no secret.

## Changes
- New `server/debugmcp.py`; `episodewave.about`, `working`; `BrowserDevice.last`. A guide, `docs/debug-mcp.md`.

## Verification
- `tests/test_debugmcp.py`: off, without a key, with wrong ones, through a proxy, from another site; marked words in every secret, and none in any answer; the sums of all files of the data
  folder before and after every tool. Each refusal of an update; the key for looking, which never gets more; a log line that says "call update".
- A page that says too much of itself, other kinds of addresses, and an update that is not begun.
- `tests/docker-smoke.sh`: the setting reaches the server through the launcher of today's image: no new Base.

## Files modified
`server/debugmcp.py`, `server/config.py`, `server/handler.py`, `server/start.py`, `server/episodewave.py`, `server/browser.py`, `server/datafolder.py`, `docs/`, `CLAUDE.md`, `tests/`
