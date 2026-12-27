# A phone, a tablet and a computer have an icon of their own

## Intent
A phone that plays was shown as a speaker or a window. **Prompts summary:** an icon of its own for a phone and a tablet, no maker's logo; one that is gone looks faint and says "Out of reach".

## Design
- What a device is comes from what the server says of it already: the `model` of a client, or a browser's name ("Safari on iPad"). No answer and nothing stored changes.
- The icons are Bootstrap's own, filled for the chosen one as the speaker is. The tablet lies down: upright it looks like the phone when it is small.
- One that is gone cannot be chosen; it can again once it answers.
- Two limits: the browser of an Android tablet says only "Android", so it is shown as a phone. Safari on an iPad tells the server that it is a Mac, so the list of who is
  signed in shows a laptop for it, as before; where the page itself plays, it knows better.
- "Out of reach" is for a browser or a client on another screen that this page plays on: of others nothing is known. A player of the house keeps its own words (asleep, not answering).
- A computer with a touch screen is a computer now. It was called "phone or tablet".

## Changes
- `static/js/devicekinds.js`: what a device is, its icon, whether it is gone. Used by the top bar, Now Playing, the picker, Settings > Devices, and the list of who is signed in.

## Verification
- `tests/devicekinds.test.js`, and a page test through all of them with a picture of one that is gone.

## Files modified
- `static/js/devicekinds.js`, `static/js/player.js`, `static/js/nowplaying.js`, `static/js/settings.js`, `static/js/outside.js`, `static/js/browser-player.js`, `static/index.html`, `static/lab/volume.html`, tests, pictures
