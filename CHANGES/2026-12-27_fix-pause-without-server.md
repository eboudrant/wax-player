# Pause works in the page while the server cannot be reached

## Intent
Listening in the browser over a slow or broken connection: what goes wrong, and what the page can do better by itself.
**Prompts summary:** try the page on a phone's screen with a slow and a broken connection, against a server with invented music: is the music cut, how long does a jump take, does the
page say that the server is away, does Play work again. Correct what is small.

## Design
Three faults of the page as a player:

- **Pause did nothing without the server.** The page asked the server, and paused when it was told to. Without an answer the music played on from what it had. Now the page pauses, or
  goes on, as the button is pressed, and tells the server. Without an answer it tells it again with the next sync that is answered, and does not follow the server's older
  word meanwhile. A later command from elsewhere counts more, and is followed.
- **A track picked up after a lost connection fetched the next one as well.** While the length of a track was not known yet, it was taken for almost over, so all of the next track came at
  once, beside the one that plays. On a slow line there was little left for that one. Now the length has to be known.
- **A line where nothing moves said nothing.** Only a connection that breaks was told. Now it is also said when the sound waits and two syncs in a row had no answer, once until there is one.

A button that fails for another player says "wax-player cannot be reached: is the server running?", as elsewhere, no longer "The player did not respond".

What the server answers, and what is stored, has not changed. When the server itself starts again, the music of a browser still stops, as before.

## Changes
- `static/js/browser-player.js`: `press`, `tell`, `_heldOver`, `sayLost`; `loadNextSoon` waits for the length.
- `static/js/player.js`: `_pressedHere`; the words of a failed button.

## Verification
- Tried with Chromium without a window, on a phone's screen size, muted, with invented tracks of 20 minutes, through a line that can be slow, cut or mute:
  - Cut, or mute for 15 s: Pause is quiet at once, stays so when the line is back, and the server knows. Before, the music played on.
  - 1.6 Mbit/s, cut for 40 s in a track of 1.07 Mbit/s: the sound is back within 2 s and stays, in two tries. With the next track fetched too, it stopped twice more in the
    next 14 s, in two tries of three.
  - One queue for all players: Pause and Play as before.
  - Mute for 40 s: the page says so after 7 s of silence, before it said nothing.
- Seven new tests of the page's player; the one for the next track fails without the change.
- All the Python and JavaScript tests.
- Not tried: Safari, a real phone.

## Files modified
- `static/js/browser-player.js`, `static/js/player.js`, `tests/browser-player.test.js`
