# The player: a wider waveform on a large screen, the volume above the buttons on a small one

## Intent
Prompts summary: on a large screen the waveform fills the width, which makes bookmarks in an episode easier to place; the VU meters are larger, the title has one line, and the volume goes up beside the
sign of the VU meters. On a phone the volume was the lowest row, where a drag set off the system's own gesture: it changes places with the buttons.

## Design
- Two columns: the cover is as large as it can be; beside it, as tall, the text, the VU meters and the buttons, 28 apart at least; the waveform, 80 high, under both.
- The heart is in the buttons' row, and a short volume in the top bar. On a window narrower than 1100 the device's name would have no room in the middle: the volume stands above the buttons, as in one column.
- The title has one line, episodes too, and fades out where it is cut. It slides once to its end when it begins. The mouse on it shows the whole name, and nothing slides meanwhile.
- One column: cover, waveform, text, volume, buttons. The waveform is half as high again where there is room, for which the cover gives 5 % of its width at most; the heart is at the right of the artist;
  the volume is one sign, the slider and the number. Without a volume the place goes to the cover. The title
  has one line here too, and an episode's two only where less movement is asked for.
- A phone on its side and the big meters stay as they were.

## Changes
- `static/js/np-layout.js`: `coverTwo` anew (`under`, `row`, `block`), `coverLow` for a low screen; `static/js/nowplaying.js`: the volume's place, the tooltip of the title.
- `shared/cases/now-playing.json`: the cases with the cover, for every client: one set of sizes.

## Verification
- `tests/np-layout.test.js`, `tests/shared.test.js`; page tests: ten sizes, the title, the volume's places.

## Files modified
`static/js/np-layout.js`, `static/js/nowplaying.js`, `static/js/longtitles.js`, `static/styles.css`, `static/index.html`, `shared/cases/now-playing.json`, `tests/`
