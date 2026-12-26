# Automatic: who opens wax-player sees what plays at home

## Intent
Music plays in the kitchen, and wax-player opens on the living room, where nothing plays. A third choice for Settings > Devices > Queue, "Automatic", shows what plays.
**Prompts summary:** a setting that opens the page on the room that plays, while a browser that plays music itself stays on its own.

## Design
The setting is chosen by hand: nothing changes for who does not choose it. As the page opens:

- a room plays: it is shown. Several do: the one last shown in this browser, else the device chosen last, else by name
- this browser plays, or was paused less than 15 minutes ago: the page stays where it was. Also when its music, cut by closing the page, goes on as it opens
- nothing plays, or no answer within a second: it stays where it was

Only as the page opens, never later under a finger: a tab that is open already keeps its room when another one opens. Loaded again, a tab
starts from the room last shown in this browser. Showing a room is only looking at it: nothing starts, stops or moves there.

For the server, Automatic is a queue per device. `/api/renderers` goes on saying `queue_mode: "device"`, with `queue_auto: true` beside it, so a client that does not know the choice
works as before. Version 26.18.0 and older read the unknown value in the settings file as "a queue per device".

`GET /api/playing` answers from what the players last saw, without asking a device, so one that is off makes nobody wait. It never tells of the music of a browser: that is for this
browser only. `known` is false for up to 15 seconds after a start, until each device that has a player was found and looked at. `ours` is false for the radio or another app.

A room is known once it was chosen in wax-player. One that only ever plays the radio or another app is not followed, so it is not shown.

## Changes
- `server/player.py`: the mode "auto", `queue_auto`, `now_playing`, `Player.sounds`.
- `GET /api/playing`; `queue_auto` in `/api/renderers`, in the answer of `/api/settings/queue_mode`, and in what `/api/hello` can. The choice is in `/api/settings` too.
- `static/js/rooms.js`: the rule. `init.js` asks while the library loads. `browser-player.js` notes when music plays here.
- The demo, the shared examples and `api.json`.

## Verification
- `tests/test_zones.py`: which devices play and in which order, no device asked, nobody's browser named, right after a start, while a command is under way.
- `tests/rooms.test.js`: the rule. Page tests: the first look is at the room that plays and no command is sent; music of its own; an answer that comes too late.
- No real device was used.

## Files modified
- `server/player.py`, `server/handler.py`, `server/renderers.py`, `server/hello.py`, `server/settingslist.json`
- `static/js/rooms.js`, `static/js/init.js`, `static/js/browser-player.js`, `static/js/settings.js`, `static/index.html`
- `demo/`, `shared/`, `tools/fake_settings.js`, `tests/`, `CLAUDE.md`
