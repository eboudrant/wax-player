# The waveform of an episode grows without a stop

## Intent
Prompts summary: "waveform load progressively! I wonder if we can animate slower that the animation never stop, fine to delay the start", and a smooth one for every client.

## Design
- A new piece comes every ten seconds or so. Each rose in 0.3 seconds, and then nothing moved. Now what is shown runs behind what is here, at a speed that leaves it something until the
  next piece, and the bars at the front rise slowly, over 7 % of the width. A late piece makes it slower, never stop.
- It begins some seconds later. Once all of it is here, the rest follows in about three seconds. A short episode is still seen to grow.
- What was there when the page was opened stands at once. Nothing moves under a finger, or where less motion is wished for.
- The sums are a rule for every client: `shared/cases/wave-front.json`.
- Drawn fifteen times a second while it grows, thirty at its end, and not at all afterwards. Nothing more is asked of the server.

## Changes
- New `static/js/wave-front.js`, used by `waveform.js`.

## Verification
- `tests/wave-front.test.js`: even, uneven and very late pieces, the end, a short one, a page that was away; the shared cases at three frame rates.
- The page test looks at the picture while nothing new comes for two seconds: each look has more in it than the one before.

## Files modified
`static/js/wave-front.js`, `static/js/waveform.js`, `static/index.html`, `shared/cases/wave-front.json`, `shared/README.md`, `CLAUDE.md`, `tests/`
