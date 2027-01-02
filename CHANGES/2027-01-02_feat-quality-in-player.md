# What file plays, in the player

## Intent
The owner's wish: see how good the music is that plays, for a network player too, and not only a format deep in the details.

## Design
- **Between the two times** of Now Playing: how good the file is, in its color (Hi-res, CD quality, Compressed), then its format, "FLAC 24/96". Too narrow: the
  format gives way, the grade stays. An episode has its grade only: its format stands under its title.
- **A tap explains it**: grade and format, that the device gets the file as it is, and the three colors.
- It says what the file is, never what the device makes of it. Something not known, or another source: nothing is shown, not half of it.
- **Only where the server says it**: it needs `as_it_is` and the track's format in the player's state, which only the Kotlin server sends. With any other server nothing
  of it is there, and nothing more is asked.

## Changes
- `static/js/soundquality.js` (new). Two colors of their own, for the light theme too (`--wx-grade-hires`, `--wx-grade-compressed`).
- `shared/cases/sound-quality.json` (new): the rules of every client, run on the page's own code.

## Verification
The cases; page tests on phone and desktop: its place, the dialog, too narrow, and nothing where it is not known, not so or not said.

## Files modified
- `static/js/soundquality.js`, `static/js/nowplaying.js`, `static/styles.css`, `static/index.html`, `shared/cases/sound-quality.json`, `tests/`
