# wax-player: context for Claude Code

## What this is
A self-hosted, Roon-like music library and player. It replaces a cancelled Roon subscription.
- Music files live on a **Synology DS1621+** (amd64, Ryzen V1500B), on a share such as `/volume1/music`.
- Playback goes to a **Cambridge Audio Evo 150 SE** over **UPnP/DLNA** (the Evo is a MediaRenderer; StreamMagic is Cambridge's app).
- The UI must reuse the **look and feel of More'Wax** (github.com/eboudrant/more-wax, the owner's vinyl collection app).
- Formats in the library: FLAC, MP3, WAV, AIFF.

Owner: GitHub `eboudrant`.

## Hard decisions already made
- **Separate repo** from More'Wax: `eboudrant/wax-player`, **public** (keep personal details out of committed files). No shared code with More'Wax.
  The More'Wax design system is **copied**, not imported: Tailwind config and `static/styles.css` tokens
  (bg `#131313`, surface `#201f1f`/`#2a2a2a`, primary `#fddcb1`, primary-dim `#e1c198`, text `#e5e2e1`,
  outline `#9a8f83`, outline-v `#4e453c`), bottom/top nav, custom modal system, cover wall (`view-shelf.js`),
  detail view pattern, hash router.
- **Runs on the NAS** in Docker with `network_mode: host` (SSDP discovery and UPnP events do not work behind the bridge network).
- Fat server / thin client (same rule as More'Wax): the browser only talks to wax-player; wax-player talks to the Evo.
- Stack: **same architecture and libraries as More'Wax** (owner decision, 2026-12-04): Python standard library only
  (`http.server.ThreadingHTTPServer` + `BaseHTTPRequestHandler`, `server.py` entry point + `server/` package, `unittest`),
  `sqlite3` for the library, `ffprobe`/`ffmpeg` subprocesses for tags, durations and cover art (no mutagen, no Pillow).
  UPnP control in Phase 2 will also be stdlib (sockets for SSDP, urllib for SOAP, http.server for GENA events).
  The Phase 0 tools in `tools/` keep aiohttp/async-upnp-client/mutagen as dev-only dependencies (`pip install -e .[tools]`);
  frontend is Tailwind CDN + vanilla JS modules, no build step.
- Images: `docker.yml` publishes `eboudrant/wax-player` on Docker Hub (amd64 + arm64, tags `main` and the short sha) after
  each merge to `main`; `release.yml` (run by hand with a version) tags `vX.Y.Z`, makes the GitHub release and pushes
  `X.Y.Z` and `latest`. Both need the `DOCKERHUB_USERNAME` / `DOCKERHUB_TOKEN` repo secrets, as on More'Wax.
- Remote access later via the owner's existing Cloudflare Tunnel (terminated on another host on the LAN):
  e.g. `player.example.com -> http://<nas-ip>:8780`. Requests then arrive from the tunnel host's IP, so any
  LAN-bypass auth must rely on Cloudflare headers, not the peer IP.
- Port 8780 (media/API), 8781 (UPnP event callback). Avoid DSM ports 5000/5001 and Synology Media Server DLNA ports.

Full phased plan: `docs/PLAN.md`.

## Current state (Phase 0 done: GO)
Phase 0 ran against the real Evo on 2026-12-03; findings are in `docs/PLAN.md` (Phase 0, "Findings").
In short: art from our own server shows (URLs must be content-addressed, the Evo caches by URL), no transcoding
needed for FLAC/MP3/WAV/AIFF, and gapless works by queueing the next track with `SetNextAVTransportURI`.
The Evo (<evo-ip>) does not answer SSDP M-SEARCH: use its description URL
`http://<evo>:8050/<udn>/description.xml` (UDN from `GET http://<evo>/smoip/system/info`).

`main` is pushed to `github.com/eboudrant/wax-player` (public); `origin` uses HTTPS with the owner's `gh` login
(`gh auth setup-git`), so `git push` works from this Mac. PRs run the CI checks listed under Conventions; merges to `main` publish the Docker Hub image.
The Claude GitHub app has no access to this repo, so pushes from claude.ai chats do not work.

Files:
- `tools/spike_evo.py`: probe for a renderer. SSDP discovery bound to the LAN IP (or `--location`), AVTransport
  actions, `GetProtocolInfo`, serves two tracks + art, plays with DIDL-Lite, tests `SetNextAVTransportURI`
  (`--seek-lead 0` plays through instead of seeking), GENA events, writes `spike-report.json`.
- `tools/play_album.py`: plays a whole album folder on a renderer, chaining tracks with SetNext; tags from
  ID3/Vorbis, then `.cue`, then file names. Logs track changes and renderer fetches with timestamps.
- `tests/fake_renderer.py`, `tests/test_spike_e2e.py`: spike against a fake MediaRenderer. Need ffmpeg (not installed on this Mac).
- `Dockerfile`, `docker-entrypoint.sh` (starts as root only to give `/data` to `PUID:PGID`, then `setpriv` to that user; without them, `/data`'s owner; `TZ` with tzdata),
  `docker-compose.synology.yml` (host network, `/volume1/music:/music:ro`, TZ), `docs/install-synology.md` (the NAS guide),
  `tests/docker-smoke.sh` (run by `docker.yml` before any push), `.github/workflows/ci.yml` (checks) and `docker.yml` (Docker Hub publish), `release.yml` (versioned release).

## Running against the Evo from this Mac Mini
Run natively, not in Docker Desktop. Use a venv (`.venv`, Python 3.14 works). Terminal.app lacks macOS Local
Network permission ("No route to host" to LAN devices); the Claude app's Terminal panel has it.
Test music is on the NAS share mounted at `/Volumes/music` (e.g. `Bandcamp/`, `Cd collection/`).
A good gapless test album: `/Volumes/music/Cd collection/Ken Ishii - Mix-Up, Volume 3` (continuous mix, WAV + cue).

## Immediate next step
Phase 2 player engine works (renderer picker, play from the web UI, gapless); see PLAN for what is left.
Phase 1 leftovers: search (FTS5), artist view, Home view. Code map: `server/renderers.py` (discovery),
`server/player.py` (queue, gapless, polling, play counting; one player per device ("zones"), chosen per page with the
X-Wax-Client / X-Wax-Zone headers, queue mode "device" like Roon or "shared" like Spotify), `server/upnp/` (SSDP, SOAP, DIDL),
`server/setup.py` (first-run wizard state, `static/js/setup.js`; `server.py` takes `--music/--data/--port/--offline`),
`server/history.py` (one row per listen in `u.listens`: times, stop position, outcome; resume points, Back into
history, size limit; `static/js/history.js` is the drawer's History tab), `server/userdata.py` (tags, likes, plays in `data/user.db`, keyed by album key and track path, never by ids),
`server/profiles.py` (profiles: likes, plays and listens are each profile's, tags shared with `added_by`; the one migration, `u.user_version` 2;
the request's profile from `X-Wax-Profile`, read in SQL as `wax_profile()`: every query on those tables names it, `/* every profile */` when meant for all,
`tests/test_profiles.py` checks; `player.Entry.by`: a track counts for whoever queued it; to come: choosing a profile, its theme and devices, listen-and-tag profiles, moving listens, deleting a profile),
`server/spelling.py` (accented names: macOS and a NAS spell them differently (NFD/NFC), so after a scan the data in user.db follows the library's
spelling; a new `u.` table keyed by a path, folder or album key must be added to its lists), `tests/test_spelling.py`,
`server/metadata.py` (album editorial: MusicBrainz + Wikidata + Wikipedia, background pass after scans, 1 req/s to MB),
`server/listenstats.py` (detailed listening stats from `u.listens`, mirrored in `demo/fake-api.js` listeningStats),
`server/browser.py` (the browser as a renderer: `BrowserDevice` answers the player's UPnP calls from the page's syncs),
`static/js/browser-player.js` (plays in the page, two `<audio>`), `static/js/pcm-player.js` (AIFF read by the page, Web Audio: files are never converted),
`static/js/links.js` (names that lead to their page: `artistLink`, plain text when there is no page; `.wx-link`, one click listener so a row or the bar does not act too),
`static/js/player.js` (picker, bar, queue), `search.js`, `stats.js` (charts: columns, heatmap, outcome bar, one tooltip),
`static/js/settings.js` `SettingsNav` (Settings is a list of seven categories and a page each, `#settings/<page>`: on a phone the list then a page,
on a desktop the list beside the page; each render writes its row's summary; "Find a setting" searches `INDEX`, so a new setting gets an entry there;
what cannot be undone goes in a `.settings-careful` box at the end of its page; devices are one line each, opened with a tap; `docs/settings-rework.md`),
`static/js/nowplaying.js` (the Now Playing screen `#now`: VU meters from `server/meters.py` levels at the precise position of
`player.PositionClock` (state.clock, page clock offset `serverOffset`), the music's own level, never the volume (`static/js/meter-scale.js`:
0 dB on the dial is 0 dBFS RMS, `tests/meter-scale.test.js`); laid out by
`static/js/np-layout.js`: one spacing everywhere, one column or two, the cover and meter sizes from the measured text, `tests/np-layout.test.js`;
a tap on the cover shows the album's details in its square (`toggleDetails`, scrolls inside), so the text beside it is one line each),
the drawer's Album tab (`album.js` loadDrawerAlbum, between History and Up next).
`server/loudness.py` (album loudness: ReplayGain tags or ffmpeg ebur128, u.album_loudness) + `server/levelling.py` (album gain
through the device volume between albums, `Player.lev`),
meter looks: `renderers.METER_THEMES` (warm, blue) and `power_w` in the meter settings, drawn by `nowplaying.js` `_drawMeter` /
`_drawBlue` (blue: -60..+3 dB, `BLUE_MIN`), chosen per device in Settings > Devices; no brand name or logo on a face (public repo),
`server/seektime.py` (the byte of a time in FLAC/MP3/WAV/AIFF, files only read; DLNA time seek answers; and the Evo's own seek byte,
lost in long silences, corrected on the next open-ended GET range request after a seek wax-player sent: `hint`/`take_hint`/`drop_hint`, `Handler._corrected_start`;
`DEBUG_MEDIA=1` logs renderer requests), `Player.seek` holds the target (`SEEK_HOLD`, `SeekHold`: in the track it was made in, moved on only while the device plays) until the device reports it,
`server/scanner.py` (new music between scans: `watch_step` looks at folder dates every `check_minutes()`, `_settle` reads a
file once its copy is done (`FILE_QUIET`), `_arriving` folders until `FOLDER_QUIET`, `arriving_album_ids()` skipped by album
info, loudness, duplicates and the trash; `tests/test_new_music.py`), `server/scanner.py` `_disc_folder_titles` (disc subfolders CD1/, Disc 2/ are one album when their titles agree but for a disc
marking or punctuation; an untitled disc joins; discs with titles of their own, like a box of albums, stay apart),
`server/albumsets.py` + `static/js/albumsets.js` (albums the owner groups into one multi-disc album: `u.album_sets`, `u.album_set_discs` by album key.
A layer over `rebuild_albums` (`_lay_sets`): `tracks.home_key` is the album key without the sets, the albums inside leave `albums` for `set_discs`
with their id and cover, and nothing of theirs is rewritten: plays, listens and loudness stay under the disc's key, so read them through
`set_discs` (or `database.HOME_KEY`) and levelling works by that key, per disc. Suggestions (`_clusters`) come from folders, never from equal
titles, which are copies. `Selection` is the Select mode of the wall), `tests/test_albumsets.py`,
`server/albumedits.py` + `static/js/albumedit.js` (the owner's corrections of an album: title, artist, year, genres; `u.album_edits` by album key.
Files are never written, and the key comes from the tags only, never from a correction, so nothing the owner liked, tagged or played moves.
`rebuild_albums` groups by the tags, then lays the corrections (`lay`): `albums` and `tracks.edit_*` say what is shown, the tag columns stay as
read. Show a track's names through `database.ARTIST`, `YEAR`, `GENRE` or `get_track`, group by the plain columns. A track by the album's artist
follows its new name, a guest does not. A set keeps its names in `u.album_sets`, only its genres here. The streamer's own screen changes with the
next track it is sent: a next track sent twice may play twice), own cover pictures in `covers.upload` (source `upload`), `tests/test_albumedits.py`,
`server/duplicates.py` (duplicate albums for Settings > Library: an error in one folder, a warning across folders, the copy to keep;
`explain` says what an error is: copies (same track titles) or a split album with tags that disagree, and only copies can be fixed; the discs
of one set (own subfolders or disc tags, other tracks) are not listed: owner decision),
`server/trash.py` (the only code that changes music folders: fixing duplicate copies from the Review list, one or several,
into `.wax-trash/`; no switch (owner decision): LAN only, a writable mount, two confirmations in the page, the typed title or
`REMOVE <n>` checked again on the server, every item checked before anything moves, one removal at a time (`_lock`); emptying the trash is separate),
`server/updates.py` + `static/js/updates.js` (new versions, Settings > Updates, `docs/app-update.md`: GitHub's latest release once a
day, `User-Agent: wax-player` only, never offline, `UPDATE_CHECK=0`; the card once a day per browser, closed per version, not for one that
failed or was left; Update and Go back, LAN only, confirmed, ask the launcher (Self-update, below). No Docker socket, ever: owner decision.
`tests/test_updates.py`),
`server/calibrate.py` + `static/js/calibrate.js`: timing calibration of the meters (click track, taps on the server's clock,
the player's poll pauses via `Player.calibrating`, the music comes back after).
Backlog from the owner: settings page to configure the scan folder(s), several folders; persist the play queue across
restarts; Screenshot Tests with fake data only (no real library content in the public repo).
Demo site (GitHub Pages): `demo/` (service worker `sw.js` + `fake-api.js` over `demo-data.js`: real albums from
`albums.txt` resolved into `catalog.js` by `tools/build_demo_catalog.py`, covers from the Cover Art Archive; the
screenshot tests keep the invented `fake-data.js`), and the Synology guide as a page (`/install/`: `demo/guide.py` makes it from
`docs/install-synology.md`, the one text; its form, `demo/install.js`, writes the project's file from the guide's example), built by `demo/build.py`, published by `pages.yml`; `node --test tests/demo.test.js` tests the fake API.
A new API endpoint or field used by the UI also needs `demo/fake-api.js` (and the screenshot mock).
Design system: wax-design, `static/wax-design/` (plan: `docs/design-system.md`): `tokens.css` (palette, roles, radii,
elevation, fonts as `--wx-` custom properties, colours as RGB channels), `tailwind-preset.js` (Tailwind's names read the
tokens), `theme.js` (`WaxDesign`: themes, apply, tokens for canvas), `themes/<id>.css` (a theme sets roles only). One theme
for the app (`server/appearance.py`, Settings > Appearance); the app's own per-theme touches and component tokens are at the
top of `styles.css`. Typography: fonts per theme (`--wx-font-*`, their web fonts `--wx-font-source`, asked for by `theme.js`), the
type scale (`--wx-text-*`, Tailwind `text-*`) times `--wx-text-scale` (Settings > Appearance > Text size, per browser). `tests/test_design_tokens.py` forbids raw colours in the app's CSS, HTML and JS: add a token instead.
Written to be shared with More'Wax later (it knows nothing about either app).
Showcase (the component lab): `static/lab/` (served at /static/lab/, and on GitHub Pages at /design/): tokens, themes side by
side, components, volume swipe; relative paths only, the app's own code on pretend data, nothing sent to a device; a new
component goes in `components.html`, a new theme shows up by itself.
Home Screen app: `static/manifest.webmanifest`, `static/icon.svg` and `static/icons/` (PNGs made from it with `sips`), `FullScreen` in helpers.js (no button when opened from the Home Screen; a pull down at the top held in full screen).
Self-update (`docs/self-update.md`): `launcher/launcher.py` is the image's first process, root.
It starts the server as the NAS user, and when asked through a pipe (`server/launch.py`: `ready <port>`, `update X.Y.Z`, `back X.Y.Z`) fetches that
GitHub release, checks `release.json`'s signature with `openssl` and `launcher/release-key*.pub`, rehearses it (`server.py --version`),
switches, and goes back if it does not answer. Code lives in `/code` (root's, never in `/data`, whose owner could swap it), the answers
in `/code/state.json`, read by `server/updates.py`; the launcher never reads `/data`. The image's version changed: the image's code runs. `tools/make_release.py` makes and signs
the files in `release.yml` (secret `RELEASE_SIGNING_KEY`, environment `release`). After a change to `Dockerfile`, `docker-entrypoint.sh` or `launcher.py`: does
the app's code need the new image? Then raise `runtime` in `launcher/runtime.json`; always `python3 tools/make_release.py --runtime-files`.
`tests/test_launcher.py` (a pretend GitHub, pretend apps), `tests/docker-update-smoke.sh` (the real image).
Backups: `server/backup.py` + `static/js/backup.js` (Settings > Backup): a zip of user.db, chosen covers, settings.json, queues
(library.db if asked), into a local folder (`BACKUP_DIR`, or Settings) daily and on demand, the last N kept; restore typed RESTORE,
LAN only, the current data backed up first, applied at the next start (`apply_pending`, before the database opens) after `_restart` (os.execv).
Before an update: `before_new_version` (first start of another released version, `data/last-version`) zips the data before it is opened.
Google Drive: `server/gdrive.py` (OAuth device flow with the owner's own API client, `drive.file` scope, a "wax-player backups" folder,
resumable uploads; secrets in `data/google-drive.json`, 0600, never in a backup or the page), `tests/test_gdrive.py` against a pretend Google.
Discogs: `server/discogs.py` + `static/js/discogs.js` (Settings > Services): the owner's personal access token (`data/discogs.json`, 0600, LAN only,
never to the page or a backup; the API answers nothing without one), links for albums MusicBrainz has none for (`u.album_discogs`, a background
pass of its own, 30 requests/min; MusicBrainz's link wins: `page_url`), covers for the picker only (`covers`, a pressing's full image on choosing:
`discogs:release/<id>`), `tests/test_discogs.py` against a pretend Discogs. `album.discogs_url` and `album.discogs_covers` drive the page.
Agent install guide: `skills/install-wax-player/SKILL.md`, and `skills/install-on-synology/SKILL.md` (in DSM's pages, in a browser;
`tests/test_install_docs.py` keeps the compose file, the guide and the skills the same), also a Claude Code plugin and marketplace (`.claude-plugin/`):
keep it in step with the README's install and configuration sections. At each release, bump the version in `plugin.json`, both `SKILL.md`,
`docs/install-synology.md` and `docker-compose.synology.yml` (the image to install; updates come from the page: `docs/nas-deployment.md`).
Run the server locally: `MUSIC_DIR=/Volumes/music python3 server.py` (or the `wax-player` entry in `.claude/launch.json`),
UI at http://localhost:8780. Library data in `data/` (gitignored).

## Related context on this machine
- More'Wax lives in `~/more-wax` (dev) and `~/more-wax-prod`. Do not modify them for this project.
- The owner also has a fork `eboudrant/WiimKnob` (ESP32 knob controlling the Evo via its StreamMagic local API); wax-player must not break it (use UPnP RenderingControl or leave volume to the knob).

## Conventions
- **Workflow (same as More'Wax): every change goes through a PR, never a direct push to `main`.**
  1. Branch from `main`: `feat/<slug>`, `fix/<slug>`, `chore/<slug>`, `docs/<slug>`.
  2. Add a change note `CHANGES/YYYY-MM-DD_<type>-<slug>.md` in the same PR (format: see any file in `CHANGES/`,
     sections Intent with a prompts summary, Design, Changes, Verification, Files modified).
  3. Commit messages use the same prefix: `feat: ...`, `fix: ...`, `chore: ...`, `docs: ...`.
  4. Push the branch, open the PR with `gh pr create`, check that the CI checks pass. The owner merges
     (auto-merge is enabled on the repo; there is no merge queue, GitHub only offers it to organization repos).
- CI checks, same names as More'Wax (`.github/workflows/ci.yml`): **Python** (unittest on 3.12, 3.13, 3.14, with ffmpeg),
  **Python Lint** (`ruff check` + `ruff format --check`), **Python Security** (`bandit -r server/ -ll --skip B104`),
  **JavaScript** (`node --check`, no `eval`), **HTML** (script references in `static/index.html`),
  **Screenshot Tests** (Playwright in Docker, `Dockerfile.test`; fake data only in `tests/screenshots/fixtures.js`, the
  whole API is mocked). After a UI change: `npm run test:screenshots:build && npm run test:screenshots:update`, look at
  the new PNGs, commit them.
  A failed Python or screenshot run leaves a page in the PR's Artifacts tab ("Python 3.x failures", "Screenshot diffs": expected,
  actual and diff pictures), made by `tools/check_report.py` and taken away when the check passes again (same-repo PRs only).
  The "PR checks" ruleset on `main` requires all of them. `docker.yml` publishes the Docker Hub image after a merge.
  Before pushing: `ruff format . && ruff check . && python -m unittest discover -s tests`.
- Lint: `ruff check .` (config in `pyproject.toml`, line length 160). Tests: `python -m unittest discover -s tests` (pytest also runs them).
- Commit trailers used so far: `Co-Authored-By: Claude ...`.
- Owner preference: do not use em dashes in drafted text (docs, commit messages, UI copy).
