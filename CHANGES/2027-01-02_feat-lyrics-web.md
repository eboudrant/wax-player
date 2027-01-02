# Lyrics in the web app

## Intent
Lyrics that lie beside the music, on the Now Playing screen. An experiment, off until it is turned on. Only with the Kotlin server.

Prompts summary: lyrics as an experimental feature; the sung line stands out and a tap on a line plays from there; two lines at the same time both show.

## Design
- A button beside the heart, only for a track that has lyrics. On two columns they take the small meters' place, else the cover's. Nothing else moves.
- The top of the sung line stands at a third. A scroll by hand or the keyboard stops the following, "Current line" brings it back.
- A part without words of five seconds or more is three dots. Without times the lyrics are plain text.
- Only a line that the edge cuts fades out. The quieter lines keep 4.5:1 in every theme.
- The words are written as text, never as HTML.

## Changes
- `static/js/lyrics.js`: the lines, the following, the sums. `nowplaying.js` and `np-layout.js`: where they stand.
- Settings > Experimental > Lyrics, with how many tracks have some. Its box is hidden on a server without lyrics. A screen reader hears, after they were turned on, that they are looked for and once how many there are.
- The text under Podcasts there is one short line too; what the server downloads for a waveform stands in `docs/using.md`.
- The demo has invented lyrics once they are turned on there.

## Verification
- `tests/lyrics.test.js`: the cases of every client, pauses, dots, the place of a line.
- `tests/screenshots/lyrics.spec.js`: on a phone and a desktop, with the keyboard, by hand, plain, with HTML in a file.

## Files modified
- `static/js/`: `lyrics.js`, `nowplaying.js`, `np-layout.js`, `settings.js`, `init.js`, `keys.js`; `static/index.html`, `static/styles.css`
- `demo/fake-api.js`, `demo/fake-data.js`, `tests/`
