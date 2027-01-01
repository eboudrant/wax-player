# Let an AI agent look for a fault

Something does not work, and you use an AI agent such as Claude Code? Wax Player can let it look inside the server. It can only look: nothing can be changed this way.

It is off, and for most people it should stay off.

## Before you turn it on

**What the agent reads goes to the company that runs it.** That is the server's log, the names of your devices, and the titles of what plays. It never gets your PIN, passwords or keys, the names of people, or your listening history.

It works at home only, never from outside.

## Turn it on

1. In the project's file, add one line under `environment`, then build and start the project again:

   ```yaml
   - DEBUG_MCP=1
   ```

2. The first start writes a key into the file `debug-mcp.key`, in Wax Player's data folder. Open that file and copy the key.
3. Tell your agent the address and the key. With Claude Code:

   ```bash
   claude mcp add --transport http wax-debug http://192.168.1.50:8780/mcp --header "Authorization: Bearer YOUR-KEY"
   ```

   The address is that of your server.

Then ask, for example: "Why does this episode have no waveform?" or "What does the server think that my browser plays?"

## Turn it off

Take the line out again, and build and start the project. To make the old key useless as well, delete `debug-mcp.key`.

## What it can read

| Tool | What it says |
|---|---|
| `log` | The newest lines of the server's log, by a word or a time |
| `now` | What each device and browser plays as the server sees it, with its volume, and what a browser's page last said |
| `episode` | One podcast episode: its kind of file, and why its waveform is there or not |
| `work` | What runs in the background |
| `requests` | When players asked for music, which part of a file, and how long it took, not which music |
| `library` | Numbers of the library, and what was left out of it |

In private listening the title is left out, and what somebody plays from outside is only counted.
