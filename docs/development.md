# How Wax Player is made

The browser only talks to Wax Player, and Wax Player talks to the players, the files and the online services.

```mermaid
graph LR
    Browser["Browser<br/><small>static/js: the page only</small>"]
    Server["Python server<br/><small>server/: library, queue, UPnP control</small>"]
    Files[("Music folders<br/><small>read only</small>")]
    Player["UPnP / DLNA player"]
    Online["MusicBrainz, Wikipedia,<br/>Apple, Deezer, Discogs<br/><small>optional</small>"]

    Browser <-->|HTTP| Server
    Server -->|ffprobe| Files
    Server -->|SOAP control, events| Player
    Player -->|fetches audio and covers| Server
    Server -.->|album info, covers| Online
```

- Server: Python's standard library, no packages. `ffmpeg` and `ffprobe` read the music. This is the one that every release has.
- **The next server**, in Kotlin: [below](#the-server-in-kotlin). In no release yet.
- Page: Tailwind and plain JavaScript. Its style, icons and fonts are in the app: the page needs no internet. See its [design showcase](https://eboudrant.github.io/wax-player/design/).

Where it keeps things: [Data storage](configuration.md#data-storage).

## Development

```bash
python3 -m venv .venv && . .venv/bin/activate
pip install ruff bandit
ruff format --check . && ruff check .
bandit -r server/ -ll --skip B104
python tools/run_tests.py
```

The tests need `ffmpeg`.

The page tests run Playwright in Docker against a mocked API with invented data
([`tests/screenshots/fixtures.js`](../tests/screenshots/fixtures.js)), on a phone (390x844) and a desktop (1280x800):

- `npm run test:screenshots:build`: once, or after dependency changes.
- `npm run test:screenshots`: compares with `tests/screenshots/{mobile,desktop}`.
- `npm run test:screenshots:update`: after a change to the page. It makes them again: look at them, commit them.

**The page's style**: Tailwind's CSS is a file in the repository, [`static/page-style.css`](../static/page-style.css). After a new style name:

- `npm run style` makes the file again (in the page tests' image, made by
  `npm run test:screenshots:build`). A page test fails while it is old, and leaves the new one with its results.
- While you work on the page, start the server with `STYLE_SCRIPT=1`: Tailwind's script makes the style in the browser, so a new name shows
  at once. Without it, a name that is not in the file does nothing. Movement is less smooth with it: judge that without.
- Write a name whole (`open ? 'px-2' : 'px-4'`), never put together (`px-${n}`): it would not be found. The page tests name one they meet.
- Two changes to the file that conflict: make it again, never join it by hand.

Every change goes through a pull request with a note in [`CHANGES/`](../CHANGES).

## The server in Kotlin

[`server-kotlin/`](../server-kotlin) is the Python server converted line by line: one program for Linux, without Python or Java. No release, image or update has it yet.
How it is written, built and tested: its [README](../server-kotlin/README.md) and [BUILD.md](../server-kotlin/BUILD.md).

| A change | Where |
|---|---|
| A fix | in both servers, in Python first, with its test in both |
| A new feature of the server | in Kotlin only: a word in `/api/hello`, a page in `server-kotlin/shared/`, a line in `server-kotlin/tools/new.txt` |
| The web app | one for both. What only the Kotlin server can is shown only when the server says so |

The check **Kotlin** compiles it and runs its tests on GitHub, when `server-kotlin/`, `shared/` or the check itself changes.

## The rest

**The demo site** is made from [`demo/`](../demo) by `python3 demo/build.py`, into `_site/`: the real page, with a pretend server in the
browser, an invented listener, and the invented albums of [`demo/demo-albums.js`](../demo/demo-albums.js). Nothing makes a sound: the pretend devices only
move a clock. After a change there: another `HISTORY_VERSION` in `demo/sw.js`. The README's pictures are taken from it: `node tools/readme_pictures.js`.

**Releases**: run the **Release** workflow with the short number (`26.6.0` for app-2026.6, see
[docs/version-names.md](version-names.md)) and its kind: `normal`, `urgent`, or `manual` for a large change. The release's
notes come first ([docs/release-notes.md](release-notes.md)), and signing needs a key
([docs/self-update.md](self-update.md#making-the-key)).

The history of the plan is in [docs/PLAN.md](PLAN.md).
