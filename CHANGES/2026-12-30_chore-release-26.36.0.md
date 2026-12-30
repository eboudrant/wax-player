# Release 26.36.0

## Intent
The question before a sleeping device is woken, the theme Wax without its rings, and the corrections of the page. **Prompts summary:** one release with what is on `main`, as a normal update.

## Design
- 26.36.0: something new is in it, so the second number goes up.
- Kind: normal.
- **Stored data:** nothing changed, in `library.db` or `user.db`. One new switch in `settings.json`, for the experiment, which is off.
- Going back to 26.35.0 needs nothing. If the experiment was used, up to 500 MB of compressed copies stay in `data/smaller/`, which that version does not tidy: they can be deleted.
- The API only got additions. The Base stays base-2026.1: nothing of the image or the launcher changed.
- `server/outward.py` is in the code, and nothing uses it yet.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- A large library's data, copied: started with 26.35.0, with this code and with 26.35.0 again. The same albums, likes, tags, plays and settings.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.36.0.md`, `.claude-plugin/plugin.json`
