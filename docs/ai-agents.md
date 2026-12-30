# Set it up with an AI agent

An AI agent that can use your computer, such as Claude Code, can install Wax Player with you and help you look after it. This repository has written
instructions for it, called **skills**. You can read them too.

| Skill | What for |
|---|---|
| [`install-wax-player`](../skills/install-wax-player/SKILL.md) | Install it on Linux, a NAS, a Raspberry Pi, a Mac or Windows |
| [`install-on-synology`](../skills/install-on-synology/SKILL.md) | Install it on a Synology, in the NAS's own pages, in a browser that the agent can use |
| [`set-up-wax-player`](../skills/set-up-wax-player/SKILL.md) | It is installed: add a music folder, find a player, set up backups, change a setting, get ready to listen away from home |

## With Claude Code

Type these two, once:

```
/plugin marketplace add eboudrant/wax-player
/plugin install wax-player@wax-player
```

Then ask in your own words: "Install Wax Player on my NAS", or "Wax Player does not find my amplifier".

## With another agent

Give it the address of the skill, for example:

> Read https://raw.githubusercontent.com/eboudrant/wax-player/main/skills/install-wax-player/SKILL.md and install Wax Player with me.

## What to expect

The skills tell the agent to:

- ask before it installs, creates or changes something on your machine;
- leave your music files alone;
- never start music or change the volume, so nothing is suddenly loud;
- never ask for your passwords, PIN or secrets: you type those yourself;
- never open Wax Player's port 8780 to the internet.

What the agent reads, such as folder names, album titles and your server's address, goes to the company that makes the agent.

The skills are instructions, not a lock. Read what your agent wants to do before you say yes.
