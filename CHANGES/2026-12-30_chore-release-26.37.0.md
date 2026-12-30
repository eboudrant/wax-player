# Release 26.37.0

## Intent
Play at the first try, a lighter list of devices and a gentler volume swipe. **Prompts summary:** one release with what is on `main`, as a normal update.

## Design
- 26.37.0: something new is in it, so the second number goes up.
- Kind: normal.
- **Stored data:** `user.db` gets four empty tables for podcasts. Nothing fills them from the page. Nothing that is there changes, in `library.db` or `user.db`.
- Going back to 26.36.0 needs nothing: that version leaves the new tables alone.
- The API got additions: a jump by some seconds, and what podcasts need. One answer is another: Play in a browser with an empty queue is refused (409, "nothing to play").
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- An invented library: started with 26.36.0, with this code and with 26.36.0 again. The same albums, likes, tags and settings.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.37.0.md`, `.claude-plugin/plugin.json`
