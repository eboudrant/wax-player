# fix: music started without a device plays on the one that is chosen

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: "I started a playback, it asks for a device, I choose it, the dialog closes, playback didn't start. I click play again and I get the sleep dialog. It should have played after the first dialog."

## Design
Without a device, starting music opens the list of devices, and what was tapped was forgotten there. Now it waits while that list is open and plays on the device that is chosen, once,
exactly as it was tapped. Closing the list drops it, and a list opened by hand has nothing waiting.

A device in that list says when it is asleep, so choosing it is the answer: it is woken without the second question. Only for that start; later ones ask as before. When a device
cannot be chosen, that is said, nothing is sent, and another one can be tapped. It holds for all that starts music: an album, a track, a playlist, a line of the history, and a place in
the queue, which plays with its queue. The rules are in `shared/cases/asleep.json`, for every client.

A device that the server knows but has not found again (after a restart, or without power) looks the same to the page. So the page asks once more before it opens the list, and when that very
device is chosen, Play goes on at its place. An answer that comes late neither closes a list that was opened since nor changes what was chosen there.

With one queue for all devices, a device that was just chosen and never asked before was not known to be asleep, and was told to play without being woken. It is asked first.

## Changes
- `static/js/asleep.js`: `waitingStart`, `hasDevice`
- `static/js/player.js`, `static/js/history.js`: use them
- `server/player.py`: `transfer` looks at a device it does not know
- `shared/cases/asleep.json`: `list`, `listed`

## Verification
- Page tests: no device, Play, one asleep is chosen, it plays with one question less; each way to start; closed; refused; a late answer; a device not found for a while; this browser. All but the closed one fail on the code before
- A server test that fails without its change. Not tried with a real device

## Files modified
- the files above, `tests/shared.test.js`, `tests/screenshots/views.spec.js`, `tests/test_sleep.py`
