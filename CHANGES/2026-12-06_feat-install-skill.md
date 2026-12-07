# feat: agent skill to install wax-player

**Date:** 2026-12-06
**Type:** Feature

## Intent

Let people ask their coding agent to install wax-player, with the agent guiding them through the requirements
(network, device, host, FFmpeg or Docker) instead of reading the whole README.

### Prompts summary

1. Asked for a skill in the repo so folks can ask their agent to install the player, guiding them with requirements.

## Design

- **One file, any agent**: `skills/install-wax-player/SKILL.md` is a plain Markdown guide with skill frontmatter.
  Steps: gather the facts (host, music location, device, network), check the requirements with commands, choose
  Docker or native Python, install (Compose for a NAS, `docker run`, or a clone), optional systemd / launchd service,
  check the result, troubleshooting table, upgrade with a backup, uninstall.
- **Rules for the agent**: music mounted read-only and never changed; ask before `sudo`, packages, firewall rules and
  boot services; no test playback or volume change on the user's devices; no internet exposure (no login); the data
  folder is deleted only on the user's yes.
- **Docker details that were not written down**: the image runs as uid/gid 999, so a bind-mounted `/data` needs
  `chown -R 999:999`; Docker Desktop has no real host networking, so macOS and Windows run natively.
- **Claude Code plugin**: the repo root is also a plugin marketplace (`.claude-plugin/marketplace.json` and
  `plugin.json`), so `/plugin marketplace add eboudrant/wax-player` then `/plugin install wax-player@wax-player`
  installs the skill. Other agents read the raw file URL.

## Changes

- `skills/install-wax-player/SKILL.md` (new).
- `.claude-plugin/plugin.json`, `.claude-plugin/marketplace.json` (new).
- `README.md`: "Install with your AI agent" section before the Quick start.
- `CLAUDE.md`: where the skill lives, keep it in step with the README, bump the plugin version at releases.

## Verification

- `claude plugin validate .` passes for the marketplace and the plugin manifest.
- In a throwaway Claude config: `claude plugin marketplace add <repo>` and `claude plugin install
  wax-player@wax-player` succeed, and the skill lands in the plugin cache.
- `docker run --rm --entrypoint id eboudrant/wax-player:latest` prints uid 999, as the skill says.
- No code change: the Python, JavaScript and screenshot checks are unaffected.

## Files modified

- `skills/install-wax-player/SKILL.md`
- `.claude-plugin/plugin.json`
- `.claude-plugin/marketplace.json`
- `README.md`
- `CLAUDE.md`
- `CHANGES/2026-12-06_feat-install-skill.md`
