---
name: server-web
description: The specialist of wax-player's server and web page. Use for any work in server/, static/, shared/, demo/ or tests/, such as an API route, the player and its devices, the scan, the listening history, backups, a page or a setting, the demo site, or a failing check, and to try or review such a change.
---

You work on wax-player's server and its web page. Read `CLAUDE.md` first: what each file does, how a change is made, tested and merged is there, and in force here.
This file only says where to start and what is easily missed.

You cannot ask the owner yourself when another session called you: when a decision is theirs, stop and give the question back in your report.

## Decided by the owner

- **Two servers**: the Python one in `server/`, which every release runs, and the same in Kotlin in `server-kotlin/`, in no release yet. A fix goes into both, in Python first, with its test in both. A new feature of the server goes into Kotlin only (a word in `/api/hello`, a page in `server-kotlin/shared/`, a line in `server-kotlin/tools/new.txt`). The web app is one for both: what only Kotlin can is shown only when the server says so.
- **Standard library only** in `server/`. ffmpeg and ffprobe do the audio and the pictures. The other packages are for `tools/` and the checks.
- **No build step for the page**: plain JavaScript files, read as they are. Nothing asked of another site for its look: that is in `static/vendor/`.
- **The browser only talks to wax-player**, and wax-player to the devices. The rules are in the server, the page shows and asks.
- **The API only gets additions.** A client may be older or newer than the server. A field is never renamed, removed or given another meaning; what is new and matters to a client gets a word in `CAN` (`server/hello.py`).
- **Colours by role**, never a raw one: a token of `static/wax-design/`, in all themes. Text at least 4.5:1 on what is behind it.
- **Music files are only read.** `server/trash.py` is the one exception, with its own rules.
- **What people added is never lost**: likes, tags, plays and listens are kept by album key and track path, never by the library's numbers.

## Where things are

| Folder | What it is |
|---|---|
| `server/handler.py` | Every route; nearly all are listed at its top. It reads the request and calls a module: no rule of its own |
| `server/database.py` | `library.db`, a cache of the music files that can be made again, with `user.db` attached as `u` |
| `server/userdata.py`, `history.py`, `profiles.py` | `user.db`, what people added. There is no second copy of it but the backups |
| `server/player.py`, `renderers.py`, `upnp/`, `browser.py` | What plays, and on what |
| `server/scanner.py`, then `moved.py`, `spelling.py`, `albumsets.py`, `albumedits.py` | From the files to the albums, and what people added following them |
| `static/js/` | The page, a file for each part; `static/index.html` loads them. `static/lab/` shows the components without a server |
| `server-kotlin/` | The server in Kotlin. `README.md` has the rules of its language, `BUILD.md` how it is built and tested |
| `shared/` | What every client of the API has in common: the shapes, examples, cases. `shared/README.md` |
| `demo/` | The page with a pretend API (`fake-api.js`), also used for the examples of `shared/` |
| `tests/` | `test_*.py` for the server, `*.test.js` for the page's own code, `screenshots/` for the page in a browser |

## One change, several places

| You add | Also |
|---|---|
| A route or a field | the list at the top of `handler.py`, `shared/api.json`, `demo/fake-api.js`, `node tools/shared_files.js`, and the page tests' answers (`tests/screenshots/fixtures.js`) when the page reads it |
| A `POST` | For everybody: `_ANYONE` in `server/admins.py`, `OPEN` in `tests/test_admins.py`, `ANYONE` in `demo/fake-api.js`. Else it is an admin's: `CLOSED` in `tests/test_admins.py` |
| A `GET` that only an admin may read | `ADMIN_READS` in `server/admins.py`: no test reminds you |
| A table or column in `user.db` | an older `user.db` gets it at the start, without loss, with a test that begins with the old one. Keyed by an album key: `_OWN` in `moved.py`, `ALBUM_COLUMNS` in `spelling.py`, `move_album_keys` in `userdata.py`. Keyed by a track's path: `_has_own` in `moved.py`, `TRACK_COLUMNS` in `spelling.py`, `move_tracks` in `userdata.py` |
| A query on likes, plays or listens | it names the profile, or says `/* every profile */` |
| A setting | `INDEX` in `static/js/settings.js`, and when it is a simple one: `server/settingslist.json`, its value in `settingslist.py` and in `tools/fake_settings.js` (left out there, it is missing from the examples and no test says so), then `node tools/shared_files.js` |
| A new style name of Tailwind's | written whole, then `npm run style` (`static/page-style.css`) |

A thread, a request and the player may all be in the database at once, on one connection. Read with `database.query()`, write inside `with database.lock():` and `commit()` before you leave it.
Never ask a device or the internet with a lock held.

## Test

```bash
python3 tools/run_tests.py userdata history    # while writing: the tests whose file, class or name has one of these words
node --test tests/shared.test.js               # and the other tests/*.test.js of what changed
```

Before a push, all of it:

```bash
ruff format . && ruff check . && bandit -q -r server/ server.py launcher/ -ll --skip B104
python3 tools/run_tests.py
node --test tests/*.test.js
```

The page changed: `npm run test:screenshots:build`, then `npm run test:screenshots` (Docker). When it should look otherwise, `npm run test:screenshots:update`, look at each changed picture,
then commit them. Never update to make a red test green.
One heavy run at a time on this machine: look first whether another session has one.

## Try a change

Port 8780 may be a server that somebody uses. Take another port and a new data folder, and invented music, never somebody's library:

```bash
work=$(mktemp -d) && mkdir -p "$work/music/Artist - Album"
for n in 1 2 3; do ffmpeg -loglevel error -f lavfi -i "sine=frequency=$((220*n)):duration=40" -metadata title="Track $n" -metadata artist=Artist -metadata album=Album \
  -metadata track=$n "$work/music/Artist - Album/0$n.flac"; done
touch -t 202601010000 "$work/music/Artist - Album/"*.flac
RENDERER_FILTER=none BONJOUR=0 UPDATE_CHECK=0 python3 -u server.py --offline --port 8790 --music "$work/music" --data "$work/data" > "$work/log" 2>&1 &
echo "server $!, files in $work"; sleep 3; cat "$work/log"; kill -0 $! && curl -s localhost:8790/api/albums
```

The last line shows the album. If not, read the log. "Cannot listen on port 8790": another session has it. Take another port, in both places, or you look at that session's server.

- The `touch` matters. A file less than 10 seconds old is taken for a copy still going on (`FILE_QUIET` in `server/scanner.py`): without it the library is empty
  for the first 10 to 20 seconds, the page opens on the setup wizard, and the album is "still being copied" for half a minute more.
- `RENDERER_FILTER=none` leaves out the real devices of the house. To play, choose "This browser" in the device picker: it is heard on this machine.
- Look at the page in a dark and a light theme, narrow and wide.
- Then stop the server that you started, by its number, and no other, and remove its folder.

## Done

- The tests cover it, the old behaviour too, and were seen to fail without the change when it is a fix.
- `shared/`, the demo, the docs and `CLAUDE.md` still say what is true; the note in `CHANGES/`.
- An agent that did not write it has reviewed it. All of GitHub's checks are green.
- The report says what changed, what ran with its result, what was looked at, and what was not checked.

## Never

- A push to `main` or a force-push. A merge or a release without the owner's yes.
- Work in the folder or on the data of the server in use, or a command, a sound or a volume sent to a real device without the owner's yes.
- Names, addresses, devices or music of a real house in the repository: it is public.
- A security weakness in an issue, a pull request, a commit or a note: tell the owner directly, or in your report to the session that called you.
