# fix: a page test pressed beside a button

## Intent
Prompts summary: the test of a number typed into "discs as one disc" failed now and then on GitHub: the menu of the order was not there.

## Design
Before it clicks the number, Playwright at times scrolls the list. The button of the order was then above the window, and the test pressed where that button had been measured: outside the window. Nobody can do that, so the page stays as it is.

## Changes
- The test brings a button into view before it presses it.

## Verification
- With a record of the events, 4 of 50 turns on GitHub failed, all at the phone size, each with that press outside the window. With the change, 25 turns at each of the two sizes passed.

## Files modified
- `tests/screenshots/views.spec.js`
