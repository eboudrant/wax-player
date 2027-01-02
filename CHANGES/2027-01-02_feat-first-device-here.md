# A client that is opened for the first time plays on itself

## Intent
Asked for by the owner: who opens Wax Player for the first time and has chosen no device hears the music where they are, and does not start the hi-fi in another room.

## Design
- New, and nothing chosen: the browser itself. A room where music plays is shown all the same (the setting Queue on Automatic).
- Such a room is no choice: when it is quiet at the next opening, the browser is on itself again. What is pressed there (Play, Pause, the volume) is a choice, and it stays.
- With one queue for everyone (Settings > Devices) it is the common device, as before.
- Nobody is moved: a browser that was used before stays with the device that it showed.
- A choice counts and stays, in the first setup too. At the address for a tablet on a stand (`/?now`), and where a browser cannot play, it is the server's saved device as before.
- The browser only names itself: no queue moves, and nothing changes for another device or for the server's saved one.
- The first setup lists the devices of the house only, as the browser is the one it begins with.
- One rule for every client: `first` in `shared/cases/play-here.json`.

## Verification
- `tests/rooms.test.js` runs the cases, and a page test looks at what the page asks.

## Files modified
- `static/js/rooms.js`, `static/js/api.js`, `static/js/browser-player.js`, `static/js/setup.js`, `static/js/player.js`, `static/js/history.js`, `shared/cases/play-here.json`, `tests/rooms.test.js`, `tests/screenshots/views.spec.js`
