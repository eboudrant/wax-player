# A line is moved without dragging it, too

## Intent
The tracks of a playlist, the discs of a set and the profiles could be put in another order only by a drag or with a keyboard. Who cannot drag does it by tapping now.

Prompts summary: "Fix it next": "Move up" and "Move down" in a menu.

## Design
- Nothing new on the screen: a tap on the six dots, without dragging, opens a menu with the line's title, "Move up" and "Move down". Enter on the dots does the same. Dragging and the arrow keys are as before.
- The menu stays open and goes along with its line, so five places are five taps. Esc gives the focus to the dots of the line that was moved.
- At an end the item is dimmed, keeps the focus, and only says the place again.

## Changes
- `static/js/linedrag.js`: `tapped`, the menu (`MoveMenu`), which the three lists share. `playlists.js`, `profiles.js`, `albumsets.js`, `onedisc.js` use it.
- When a move was not saved, the focus goes back to the line's dots, unless somebody has gone on meanwhile (`PopMenu.undone`).
- The dots take a finger on 44 by 44 pixels now, in a playlist and in a set; what is seen stays as it was.
- A screen reader hears the new place of a disc as well. "Move up" and "Move down" in Up next come from the texts too.

## Verification
- Page tests on a phone's and a desktop's size for each of the three lists: taps, Enter, the ends, Esc, a drag that opens no menu, an order that was not saved.
- The test "opening Settings asks for new versions" waits for the library before it goes back: two quick addresses were one change for the page, now and then.

## Files modified
- `static/js/`: `linedrag.js`, `order.js`, `playlists.js`, `profiles.js`, `albumsets.js`, `onedisc.js`, `player.js`; `static/styles.css`, `static/texts/en.js`; tests
