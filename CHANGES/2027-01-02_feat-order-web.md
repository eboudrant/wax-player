# The library's tabs and tags in an order of one's own, in the web app

## Intent
Everybody has the tabs and the tags they use most at the front. Only with the Kotlin server, and each profile has its own.

Prompts summary: only in the web app; no mode and no arrow buttons: a long click, then drag and drop; a small menu beside it for the keyboard.

## Design
- A tab or a tag that is held for 0.4 seconds lifts and is dragged; the others make room. A short click opens it as ever, and a finger that moves sooner scrolls the row.
- Held and let go in its place, a right click, the menu key or Shift+F10: "Move left", "Move right", and "Usual order" once it was changed.
- "Liked" stays before the tags. The web app opens with the first tab.
- Changed at home only, as the server has it.
- Nothing can be moved before the server has said the order, or after it could not be read: it would be written over. Changes are sent one after the other; what is not
  saved goes back to what the server has.

## Changes
- `static/js/holddrag.js`: the holding and dragging of a name in a row. `static/js/order.js`: the order, its menu, and what is said to a screen reader.
- `static/js/popmenu.js`: an item can leave the menu open, and can be dimmed at an end: it keeps the focus and says the place again.
- `static/js/library.js`: the tags are drawn anew only when something of them changed.
- The demo keeps an order too.

## Verification
- `tests/order.test.js`: the server's cases, and a move with a tab that is hidden. `tests/demo.test.js`.
- Page tests on a phone's and a desktop's size: dragged, put back with Esc, the menu by mouse, keyboard and holding, a server without it. With a mouse, and with touch events on the phone: the row scrolls when the finger moves at once, and stays while a tab is held. Not yet on a real phone.

## Files modified
- `static/`: `js/holddrag.js`, `js/order.js`, `js/popmenu.js`, `js/library.js`, `js/profiles.js`, `js/init.js`, `index.html`, `styles.css`, `texts/en.js`; `demo/fake-api.js`; tests
