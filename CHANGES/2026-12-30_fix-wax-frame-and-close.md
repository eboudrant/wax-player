# fix: the keyboard's frame in the theme's colour, a lighter close button on white

**Date:** 2026-12-30
**Type:** fix

## Intent
Prompts summary: look at the theme Wax in the places not seen yet; the design review asked for these two.

## Design
- What had no frame of its own for the keyboard got the browser's, which is blue. All buttons and links have the theme's now, 2 px away from the text.
  One rule in `:where()`: whatever has a rule of its own keeps it. Firefox still draws its own frame: Tailwind's base rule for it is stronger.
- On a white sheet the round close button was the dark veil made for covers, the heaviest thing there. It is a light grey circle; over a cover
  nothing changes.

## Changes
- `static/styles.css`

## Verification
- A page test, on a phone and a desktop

## Files modified
- `static/styles.css`, `tests/screenshots/views.spec.js`
