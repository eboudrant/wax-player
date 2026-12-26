# Black hifi's Now Playing without stripes

## Intent
The Now Playing screen of Black hifi had vertical stripes.
**Prompts summary:** what are the vertical stripes on the background of Now Playing for Black hifi? Remove them.

## Design
- They were meant as the grain of walnut: thin lines that came again every 43 pixels, over broad bands of light. With the cover's colour on they were drawn twice, and looked like stripes, not wood.
- The lines and the bands are gone. The background is plain, or has the cover's colour. The walnut sides stay.
- Silver hifi keeps its light on aluminium, and the top bar its brushed metal.

## Changes
- One rule less in `static/styles.css`.

## Verification
- The background before and after, without a cover's colour and with three.
- The page tests on GitHub, with new pictures of Now Playing.

## Files modified
`static/styles.css`, `tests/screenshots/`
