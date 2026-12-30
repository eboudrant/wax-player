# feat: a device that sleeps is not woken unasked

**Date:** 2026-12-29
**Type:** feat

## Intent
Prompts summary: "I don't want to start blindly a playback on a device that was on sleep": a question with two buttons, wake the device or play here.

## Design
When music is started for a device that sleeps, a small dialog asks where to play: "Wake up Living Room" or "Play in this browser". Nothing is sent before the
answer, and closing it plays nothing. It comes for an album, a playlist, a track, Play, Next, Previous, a place in the queue and a line of the history, and when a
sleeping device is chosen in the list while music plays (there the other answer is "Keep playing on ..."). Not for Pause, for adding to the queue, nor for the power button.

"Play in this browser" plays what was tapped. When the tap named nothing (Play, Next), it plays the queue of that device here, from the place the device
shows, or from its start when it was over. That device keeps its own queue, unless there is one queue for all. After "Wake up" it does not ask again for 20 seconds. The question closes by itself when the device wakes or the page shows another one.

The page asks the server how the device is before a start when it last heard more than 1.5 seconds ago, so the question is not missing for a device that has just
gone to sleep. After a long time away an
answer is needed: without one nothing is sent. When another device is chosen meanwhile, no answer sends it anything. No answer of the server is new. The rules are in `shared/cases/asleep.json`, for every client.

## Changes
- `static/js/asleep.js`: new; `player.js`, `history.js`: what starts music asks it first
- `static/index.html`, `static/styles.css`: the dialog, two answers side by side or one below the other
- `demo/fake-api.js`: Studio sleeps in the demo, and a line of the history wakes a device
- `shared/cases/asleep.json`, `shared/README.md`, the component lab

## Verification
- Page tests on a phone and a wide page, the cases on the page's own code, and a picture

## Files modified
- `static/`, `demo/fake-api.js`, `shared/`, `tests/`, `CLAUDE.md`
