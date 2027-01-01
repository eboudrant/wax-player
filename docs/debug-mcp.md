# Let an AI agent look for a fault

Something does not work, and you use an AI agent such as Claude Code? Wax Player can let it look inside the server. It can only look: nothing is changed this way. If you want, it can also install new versions.

It is off, and for most people it should stay off.

## Before you turn it on

**What the agent reads goes to the company that runs it, under that company's terms.** That is the server's log, which can name your albums and files, the names of your devices, and the titles of what plays now, also what others at home play: tell them. A device's name can hold a person's name, such as "Anna's speaker".

Wax Player leaves out your PIN, passwords and keys, who listens, and what was played before. An agent that looks often can still note what plays.

It works at home, or over a private network of your own such as Tailscale, never from the internet.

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

## Let it install new versions too

Write `DEBUG_MCP=update` instead of `DEBUG_MCP=1`. A second key comes into the file `debug-mcp-update.key`: give your agent that one. The first key goes on to look only.

The agent can then install the latest version and nothing else. It has to name that version, and most agents ask you first. Wax Player refuses when

- something plays, or a scan or a backup runs;
- the version is less than a day old, unless it is urgent;
- it is a large change, or needs a new image: those you start yourself;
- it was tried this way before.

Your data is saved first, as with every update, and Settings > Updates says that it came this way.

## Turn it off

Take the line out again, and build and start the project. To make the old keys useless as well, delete `debug-mcp.key` and `debug-mcp-update.key`.

## What it can read

| Tool | What it says |
|---|---|
| `log` | The newest lines of the server's log, by a word or a time |
| `now` | What each device and browser plays as the server sees it, with its volume, and what a browser's page last said |
| `episode` | One podcast episode: its kind of file, and why its waveform is there or not |
| `work` | What runs in the background |
| `requests` | When players asked for music, which part of a file, and how long it took, not which music |
| `library` | Numbers of the library, what was left out of it, and the latest version |
| `update` | Installs the latest version. Only with the second key |

In private listening the title is left out, and what somebody plays from outside is only counted.
