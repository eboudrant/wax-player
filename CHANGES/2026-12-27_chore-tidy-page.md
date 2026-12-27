# The page, a little tidier

## Intent
Four things were written more than once, and one line in the first start promised a little too much.
**Prompts summary:** small clean-ups that change nothing one sees.

## Design
- "wax-player cannot be reached" was typed by hand in four places: it is one constant beside `failureText`, and `ownWords` for answers that say themselves what is wrong.
- The two small chips of an album ("4 tracks so far", "Discogs") had the same look written twice: `.info-chip`.
- The list of nine choices in the settings with the same eleven classes: `.settings-select`.
- A colour that nothing used is gone.
- The first start says of "Stay offline": "Nothing leaves your network, unless you set it up yourself." A backup to Google Drive, for example, is set up by the owner and does.

## Changes
- `static/js/api.js`, `admins.js`, `invite.js`, `outside.js`, `setup.js`, `album.js`, `discogs.js`, `backup.js`, `static/index.html`, `static/styles.css`, `static/wax-design/tokens.css`, `static/lab/components.html`

## Verification
- In a browser on invented data: a choice drawn with the class and one with the old classes have the same computed style. The page tests compare every other picture.

## Files modified
- the files above, and the picture of the first start's third step
