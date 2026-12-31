# Release 26.40.0

## Intent
The library by record label, Wax in black only, a phone that plays only for itself, and a page that runs only its own scripts. **Prompts summary:** one release with what is on `main`, as a normal update.

## Design
- 26.40.0: something new is in it, so the second number goes up.
- Kind: normal, for the owner to say.
- **Wax is black** whatever the device's own setting is: who has a light device sees their page turn black, so the notes say it, and that Silver hifi is the light one.
- **A phone, tablet or browser is a device for itself only:** for a house with one queue for every device this changes what people see, so it has an entry of its own.
- **Stored data:** nothing new. The labels are looked up and kept since 26.38.0; this version shows them. When a browser was the device of everybody, the settings name the last device at home instead, once.
- Going back to 26.39.0 needs nothing.
- The API got additions only: `/api/labels`, the `labels` of an album, how far the looking up is in `/api/status`.
- The Base stays base-2026.1: nothing of the image or the launcher changed.

## Changes
- The release notes and the plugin's version. The list of certified devices was looked at again: nothing new.

## Verification
- An invented library: started with 26.39.0, with this code and with 26.39.0 again. The same albums, like and tag.
- A page of 26.39.0 left open while the server became this version went on working, without an error. It loads itself anew when nobody uses it, or with one reload.
- Not tried: a real sign-in from outside, a cover from another site and a device's test.
- The dry run of `release.yml` comes after the merge, before the release.

## Files modified
- `server/releases/26.40.0.md`, `.claude-plugin/plugin.json`
