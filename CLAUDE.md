# wax-player: context for Claude Code

## What this is
A self-hosted music library and player.
- Music files live on a **Synology DS1621+** (amd64, Ryzen V1500B), on a share such as `/volume1/music`.
- Playback goes to a **Cambridge Audio Evo 150 SE** over **UPnP/DLNA** (the Evo is a MediaRenderer; StreamMagic is Cambridge's app).
- The UI must reuse the **look and feel of More'Wax** (github.com/eboudrant/more-wax, the owner's vinyl collection app).
- Formats in the library: FLAC, MP3, WAV, AIFF, and AAC in `.m4a`, sent as it is (`media.kinds`; Apple Lossless is left out and counted for now: many players and browsers have none, `tests/test_m4a.py`).

Owner: GitHub `eboudrant`.

## Hard decisions already made
- **Separate repo** from More'Wax: `eboudrant/wax-player`, **public** (keep personal details out of committed files). No shared code with More'Wax.
  The More'Wax design system is **copied**, not imported: Tailwind config and `static/styles.css` tokens
  (bg `#131313`, surface `#201f1f`/`#2a2a2a`, primary `#fddcb1`, primary-dim `#e1c198`, text `#e5e2e1`,
  outline `#9a8f83`, outline-v `#4e453c`), bottom/top nav, custom modal system, cover wall (`view-shelf.js`),
  detail view pattern, hash router.
- **Runs on the NAS** in Docker with `network_mode: host` (SSDP discovery and UPnP events do not work behind the bridge network).
- Fat server / thin client (same rule as More'Wax): the browser only talks to wax-player; wax-player talks to the Evo.
- Two servers since 2027-01-01 (owner decision): the Python one below, which every release, image and update runs, and the same in Kotlin, `server-kotlin/`, which is to take its place and is in no release
  yet. A fix goes into both, a new feature of the server into Kotlin only. The web app is one for both.
- Stack of the Python server: **same architecture and libraries as More'Wax** (owner decision, 2026-12-04): Python standard library only
  (`http.server.ThreadingHTTPServer` + `BaseHTTPRequestHandler`, `server.py` entry point + `server/` package, `unittest`),
  `sqlite3` for the library, `ffprobe`/`ffmpeg` subprocesses for tags, durations and cover art (no mutagen, no Pillow).
  UPnP control in Phase 2 will also be stdlib (sockets for SSDP, urllib for SOAP, http.server for GENA events).
  The Phase 0 tools in `tools/` keep aiohttp/async-upnp-client/mutagen as dev-only dependencies (`pip install -e .[tools]`);
  frontend is Tailwind + vanilla JS modules. Its CSS is a file in the repository, `static/page-style.css`, made by `npm run style` (`tools/page_style.js`)
  after a new style name in `index.html` or `static/js/` (write a name whole, never glued from pieces: a page test names what is missing);
  `STYLE_SCRIPT=1 python3 server.py` has Tailwind's script make it in the page while you work. No other build step. What the page needs of others (Tailwind, icons, fonts) is in
  `static/vendor/`, fetched by `tools/vendor_files.py`: the page asks no other site for its look (`tests/test_vendor.py`).
- Images: `docker.yml` publishes `eboudrant/wax-player` on Docker Hub (amd64 + arm64, tags `main` and the short sha) after
  each merge to `main`; `release.yml` (run by hand with a version) tags `vX.Y.Z`, makes the GitHub release and pushes
  `X.Y.Z` and `latest`. Both need the `DOCKERHUB_USERNAME` / `DOCKERHUB_TOKEN` repo secrets, as on More'Wax.
- From outside: only port 8782 (`server/door.py`), through a proxy or a tunnel, with a Google sign-in. Port 8780 has no sign-in: no proxy or tunnel leads there.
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
X-Wax-Client / X-Wax-Zone headers, queue mode "device" (a queue each) or "shared" (one for all); "auto" is "device" for the server
(`queue_auto`), and a page that opens shows the room that plays: `static/js/rooms.js`, from `/api/playing`), `server/upnp/` (SSDP, SOAP, DIDL),
`server/turns.py` (several people's songs in one queue, one for each person, round and round: `Player.begin_turns`, `Entry.guest`: such a song counts in nobody's listening; the jam turns it on), `tests/test_turns.py`,
`server/jam.py` (a jam: friends add songs to what plays at home. `ready()` is the one question; off until an admin turns it on, and only while the door may be open; the guide is `docs/jam.md`; in memory only,
`end` is the one way out; its code is in an answer for home only, never at the door; its guests come in at the door only, under `/jam`: `door.GUEST` says what answers them, `server/guests.py` makes every answer field by field, with random words (`jam.Words`) for songs and covers, `static/guest/` is their page, which loads nothing of the app and never writes a name as HTML; `tests/test_jam_guests.py`, `tests/screenshots/guest.spec.js`; `static/js/jam.js`: the button and the line in Up next, whose song is whose, the window "Your jam"; `/api/status` says `jam`: "", "can", "runs"), `tests/test_jam.py`,
`server/pausetimes.py` (one line in the log for each pause and play of a client: when it came, was sent, was taken, and was so; no title),
`server/sonos.py` (Sonos groups, only for a device with ZoneGroupTopology: a group is one line and plays through its leader, `renderers.plays_for`;
the group's volume; the queue follows a new leader, `player._music_moved`; `tests/fake_sonos.py` is a pretend home, never tried on a real one),
`server/setup.py` (first-run wizard state, `static/js/setup.js`; `server.py` takes `--music/--data/--port/--offline`),
`server/history.py` (one row per listen in `u.listens`: times, stop position, outcome; in the order of `began`, when the sound began, never of the ids; resume points, Back into
history, size limit; `static/js/history.js` is the drawer's History tab), `server/userdata.py` (tags, likes, plays in `data/user.db`, keyed by album key and track path, never by ids; `u.last_changes`, when each like and tag was last changed, `u.old_names`, what moved albums and tracks were called for a year: `tests/test_late_data.py`),
`server/streamed.py` + `server/streamformat.py` (off until it is turned on in Settings > Wax Everywhere, `SETTING`: a track as MP3, sent while ffmpeg makes it, with its
size known before; all that would change with another format is in `streamformat.py`, with `RECIPE` raised when the bytes change), `tests/test_streamed.py`,
`server/profiles.py` + `static/js/profiles.js` (profiles: likes, plays, listens, incognito, theme, meters' look and the cover's colours are each profile's (`setting`, `keep`: main's stay where they were
in settings.json), tags shared with `added_by`; the one migration, `u.user_version` 2;
the request's profile from `X-Wax-Profile`, read in SQL as `wax_profile()`: every query on those tables names it, `/* every profile */` when meant for all,
`tests/test_profiles.py` checks; `player.Entry.by`: a track counts for whoever queued it, until another person presses Play once the music is over, or picks a track in a queue that one person made (`Player._theirs`);
each browser remembers who listens (`wp.profile`) and is asked once there are two; `apiGet` asks again when the person changed meanwhile, `_everythingAgain` reads the page anew:
something new that is personal goes there; `state.profile` says who an answer is about; their order is an admin's (`order`, `u.profiles.place`), on the screen only: the answers' list stays as it is, `MAIN` first, which clients go by, and the page sorts by `place`; only a profile with nothing in it can be removed; never call it a lock or private;
`server/admins.py` + `static/js/admins.js`: the admins' PIN, typed in `static/js/numberboxes.js` when it has 4 digits (`u.profiles.can_edit`; the first profile is one until another is and it is taken away: there always is one). Once there is a PIN, a POST is an admin's
unless `_ANYONE` lists it: a new endpoint that everybody may use goes there (`tests/test_admins.py` has both lists, `demo/fake-api.js` its own `ANYONE`).
`data/admin.json` (0600, hashes) is in no backup; deleting it is the way back from a forgotten PIN. The page's token is a cookie, `Admins.ok()` says what to show;
to come: devices for each person, moving listens, deleting a profile),
`server/moved.py` (a folder renamed or moved: a scan remembers what went (`gone_tracks`, 90 days) and the owner's data follows to the one album with the
same files, never when two fit; a new `u.` table keyed by album key must follow in `userdata.move_album_keys`), `tests/test_moved.py`,
`server/spelling.py` (accented names: macOS and a NAS spell them differently (NFD/NFC), so after a scan the data in user.db follows the library's
spelling; a new `u.` table keyed by a path, folder or album key must be added to its lists), `tests/test_spelling.py`,
`server/metadata.py` (album editorial: MusicBrainz + Wikidata + Wikipedia, background pass after scans, 1 req/s to MB),
`server/labels.py` (the label an album came out on first: the editions of a matched album at MusicBrainz, by its number there and nothing else; `u.album_labels`; a pass of its own
that lets new music go first; `/api/labels` lists them with their albums, `labels.one` says which names are one label), `static/js/labels.js` (the tab "Labels", `#library/labels[/<id>]`, and the labels of an album's page; `shared/cases/labels.json`), `tests/test_labels.py`,
`server/listenstats.py` (detailed listening stats from `u.listens`, by the listener's time zone (its name), mirrored in `demo/fake-api.js` listeningStats),
`server/browser.py` (the browser as a renderer: `BrowserDevice` answers the player's UPnP calls from the page's syncs),
`static/js/browser-player.js` (plays in the page, two `<audio>`), `static/js/pcm-player.js` (AIFF read by the page, Web Audio: files are sent as they are, but for what `server/streamed.py` does from outside),
`server/door.py` (a second port for outside, off until an admin turns it on, and never open without an admin PIN: everything is refused there before a route is looked for, but for what `OPEN` and `INSIDE`
name; a new endpoint stays closed there until it is written down; port 8780 stays home's, without a sign-in), `tests/test_door.py`,
`server/signin.py` (signing in with Google at that port: the people on the list, each with one profile, and their sessions; `data/google-signin.json`, `data/signed-in.json`, 0600,
never in a backup, the secret never in a page; `static/sign-in.html`; set at home in Settings > Wax Everywhere, `static/js/outside.js`, `/api/outside`, whose switch opens and
closes the port, `door.follow`: `signin.is_on` is the one question whether it may be open; `OUTSIDE=0` forbids it; `tests/test_outside_switch.py`), `tests/test_signin.py` against a pretend Google,
`server/invitation.py` + `static/js/invite.js` (devices let in by a square code: one invitation at a time, in memory, 15 minutes, once; the device's own key comes as `X-Wax-Key`, its hash in
`data/devices.json`, 0600, in no backup; "signed_out" only when it is sure, else "trouble"; at home, where the name may lead nowhere, a device takes it by hashes (`reserve`) and comes in outside within 30 days; a device without a camera takes the same invitation at home by 8 typed digits, five wrong ones in all, with a secret of its own (`take_typed`); `shared/cases/invitation.json`; `static/js/qr.js` makes the code, our own), `tests/test_invitation.py`,
from outside (`tests/test_outside.py`): each as their own profile, playing in their own browser only (`player.browser_zone`, `Player.whose`), nothing of the house in an answer (no folder's
place, no device, nobody else), and a share each of answers, music and copies (`door.Each`, `DoorServer`). In the page `OUTSIDE` (`static/js/api.js`) and `data-home` on what is for home only: a new
button that changes the library, a device or a setting gets it; the owner's guide is `docs/listen-from-outside.md`, linked from Settings > Wax Everywhere and the README; `server/outsidecheck.py` asks that address with a number of its own and looks at which port it arrives, home or outside, never "all is well" when it could not see,
`server/playlists.py` + `static/js/playlists.js` (playlists, each profile's own: `u.playlists`, `u.playlist_tracks`; a line is dragged by `static/js/linedrag.js`, as in Settings > Profiles; a change says what is done to which line, by its number `item`, never
how the list looks afterwards; `_mine` is the one way to a list; `shared/cases/playlists.json` runs on the server and on `demo/fake-api.js`; a track's buttons in every list are `Playlists.trackButtons`), `tests/test_playlists.py`,
`static/js/decades.js` (the row "Decades" above one's playlists: a playlist for each decade, made by playing it, that follows the library; only the Kotlin server has it, `decades.kt`; its mark is its id, and a picture for a tile is one file, `static/decades/<decade>.jpg`, named in `PICTURES`), `tests/decades.test.js`,
`static/js/podcasts.js` (the Podcasts tab, `#podcast/<id>`, adding from a link (home only), and what an episode is while it plays: `isEpisode(t)`, `body.plays-episode`, where
`.for-music` gives its place to `.for-episode`, 10 seconds back and forward (`static/js/jumps.js`: quick taps add up into one jump, `shared/cases/jump-taps.json`); an episode has no album or heart, and its waveform and levels come later: look at `isEpisode` before using a track's number;
likes of episodes: `u.podcast_likes`, by the episode's number, each profile's own, `GET /api/podcasts/liked`, `tests/test_episode_likes.py`; bookmarks in an episode: `server/podcastmarks.py` (`u.podcast_marks`; an id is made by the client and stays with its episode and place,
one that was taken away never comes back, taking away always works, the text is in no log and no list) and `static/js/bookmarks.js` (the button, the dots on the waveform, the list in the drawer in place of its tabs: `drawerTab` "marks"; where a drag snaps to a dot and which are one place for a finger: `static/js/mark-dots.js`, `shared/cases/bookmark-dots.json`),
`tests/test_podcastmarks.py`; `fmtSound` says what an episode's file is;
invented podcasts only in the demo: `PODCASTS` in `demo/fake-data.js`),
`static/js/acts.js` (what a button does: `data-on-click="queueJump(3)"`, never `onclick="..."`: the page comes with a header, `pagefiles.may`, that lets the browser run our files and no
other script. The words are read without eval: calls with plain values, `this.value`, `this.dataset.x`, `event`; more than that is a function of its own. What may be called is named one by one
at the end of its file, `Acts.add({ showAlbum })`, `Acts.of('Outside', Outside, 'add turn')`, never what takes an address, a selector or HTML; what comes from outside goes into `data-x`; a picture
that does not come has `data-broken` (helpers.js). `tests/acts.test.js` reads them all, and every page test looks at each button it meets),
`static/js/texts.js` + `static/texts/<language>.js` (what the page says, by key, so that it can be translated: `say('sleep.minutes', { n })`. Done so far: the sleep timer, Stats, the jam at home, the meters' timing, the device test, Wax Everywhere with invitations, Updates with the release notes' window, playlists, sets, the first start, the Now Playing screen with the lyrics. A page of `static/lab/` that loads one of these scripts loads the texts too. What index.html says itself has its key in `data-say` (`-label`, `-title`, `-placeholder`); words with an element round a value: `sayHtml`;
numbers and dates go through `Texts`; a file of a language may hold words and nothing else;
a new text of a part that is done goes in `en.js`, a whole sentence each, never glued from pieces, with `{ one, other }` for a number, and through `esc()` in HTML; `?texts=long` in the address
shows a made-up longer language; `tests/texts.test.js`),
`static/js/links.js` (names that lead to their page: `artistLink`, `genreLink`, `tagLink`: show an artist, a genre or a tag only through them; plain text when there is no page; `.wx-link`, one click listener so a row or the bar does not act too),
`static/js/volume-swipe.js` (how far a finger moves the volume: up or down 5 at most in any 250 ms, a flick exactly that, and nothing louder is given on the way;
`shared/cases/volume-swipe.json`, `tests/volume-swipe.test.js`; to try with a finger: `static/lab/volume.html`),
`static/js/player.js` (picker, bar, queue), `search.js`, `stats.js` (charts: columns, heatmap, outcome bar, one tooltip),
`static/js/settings.js` `SettingsNav` (Settings is a list of categories (`PAGES`) and a page each, `#settings/<page>`: on a phone the list then a page,
on a desktop the list beside the page; each render writes its row's summary; "Find a setting" searches `INDEX`, so a new setting gets an entry there;
what cannot be undone goes in a `.settings-careful` box at the end of its page; devices are one line each, opened with a tap; `docs/history/settings-rework.md`),
`static/js/nowplaying.js` (the Now Playing screen `#now`, which never opens by itself: wax-player opens minimized, `init.js` `startPlace`, also after ten minutes away; `/?now` is the address for a tablet on a stand: VU meters from `server/meters.py` levels at the precise position of
`player.PositionClock` (state.clock, page clock offset `serverOffset`), the music's own level, never the volume (`static/js/meter-scale.js`:
0 dB on the dial is 0 dBFS RMS, steps wider towards the top, a 250 ms average, `sensitivity` per device, `tests/meter-scale.test.js`); laid out by
`static/js/np-layout.js`: one spacing everywhere, one column or two, the cover and meter sizes from the measured text, `tests/np-layout.test.js`;
a tap on the cover shows the album's details in its square (`toggleDetails`, scrolls inside), so the text beside it is one line each),
the drawer's Album tab (`album.js` loadDrawerAlbum, between History and Up next).
`server/loudness.py` (album loudness: ReplayGain tags or ffmpeg ebur128, u.album_loudness) + `server/levelling.py` (album gain
through the device volume between albums, `Player.lev`),
meter looks: they follow the app's theme (`appearance.py`, `METER_LOOKS` for a theme with two), drawn by `nowplaying.js` `_drawMeter` /
`_drawBlue` (blue: -60..+3 dB, `BLUE_MIN`); `renderers.METER_DEFAULTS` are the settings of each device (`power_w`, `delay_ms`, `sensitivity`); no brand name or logo on a face (public repo),
`Player._sleep_if_idle` (asleep after `renderers.idle_sleep` minutes with nothing playing, 20 by default: the Evo's own power-down never comes while it is polled),
`server/capabilities.py` (what a device can do and what is on now: volume, levelling, gapless, seek, formats; "" means it can, else why not. Ask it
before offering something for a device, never the model's name. `look` asks the device, never with a lock held; the others only read), `tests/test_capabilities.py`,
`server/devicetest.py` + `static/js/devicetest.js` (Settings > Devices, "Test this device": a thread that plays, looks and asks; `Player.testing` refuses commands
meanwhile; `STEPS`, `REQUIRED`, `verdict`; raise `TEST` when the steps change), `server/testsounds.py` (its sounds, made with ffmpeg in `data/devicetest/`; raise `MAKE` when
they change), `tests/test_devicetest.py`,
`server/devicereport.py` (the test's report: `FIELDS` and nothing else, `check` on both sides, a prefilled GitHub form, the app sends nothing), `tools/device_reports.py`
(run by the workflow of `eboudrant/wax-player-certified`, the reports' own repository: an issue, the owner's label, then a file for each model; its files are in
`tools/certified-repo/`; a report is a stranger's text, never repeated or run; `docs/device-certification.md`), `tests/test_devicereport.py`,
`server/certified.py` + `server/devices.json` (certified models, the mark in the picker and Settings > Devices; brought by `tools/device_list.py` from that
repository: run it in each version's PR; it says what to expect, never what to offer: that is `capabilities.py`), `tests/test_certified.py`,
`server/sleeptimer.py` + `static/js/sleep.js` (the sleep timer, one per player, our own: the streamer's turns the volume down and knows no albums;
"after the album" works through `Player._next_pos`, which then says None, so no next track is sent; `go_to_sleep`, `wake`: StreamMagic
`system/power` ON / NETWORK, Cambridge devices only. Asleep, a device forgets its track and still says "paused": `Player._slept` keeps the place),
`tests/test_sleep.py`,
`server/media.py` (the one place that looks inside files with ffprobe and ffmpeg: tags, picture, pixels, outline, levels, loudness, as plain values; the rules in `tags.py`, `art.py`, `covercolors.py`,
`waveform.py`, `meters.py`, `loudness.py` know no program; `by`: a program that runs the server inside itself gives its own decoder, and `server/tagread.py` reads the tags), `tests/test_media.py`, `tests/test_tagread.py`,
`server/start.py` (the start in parts: `data`, `begin` with `PARTS`, `answer`, `end`: `server.py` does all of it, another Python program can run the server inside itself, without a port; something new that
runs by itself becomes a part; every module must load without `ssl`, `resource` and OpenSSL, and `outward.lines_by` is then the way to https), `tests/test_start.py`,
`server/datafolder.py` (asked by `server.py` before `config.py` is read: may it write in the data folder? If not it says so once, with the folder, the user and what to press on a Synology, and waits, never a loop; it changes
no permission; a new name in the data folder goes in `OTHERS`), `tests/test_datafolder.py`,
`server/serverlog.py` (what the server prints, kept for 7 days in `data/log/`, no request's line; Settings > Updates > Server log: `/api/log`, `/api/log/file`, an admin at home, the web page only; so a new
`print` holds no title that was played, no search, no secret), `tests/test_serverlog.py`,
`server/debugmcp.py` (`DEBUG_MCP=1` in the container: an AI agent with the key in `data/debug-mcp.key` looks inside, `POST /mcp` at home's port; off it is a 404 like any other; it only reads, but for `update` (`DEBUG_MCP=update`, a key of its own, the nightly update's gate, once a version: the one exception); no tool takes a path or a pattern,
and nothing of it says a secret, a person or what was heard; `docs/debug-mcp.md`), `tests/test_debugmcp.py`,
`server/outward.py` (the one way out to an address that a person typed or a feed named, for podcasts: https to a public address only, each redirect looked at anew, limits; nothing
else may fetch one, and no check can be turned off; `tests/test_outward.py`),
`server/fetching.py` (the one way to ask the services the server knows by name, MusicBrainz, the cover shops, Discogs, Google, GitHub: https at each step, `hosts`, `follow=False` with a token along, an end to
every answer, whatever goes wrong an OSError; no `urlopen` for one of these), `tests/test_fetching.py`,
`server/podcasts.py` (podcasts, off until an admin turns them on in Settings > Experimental: `ready()` is the one question, asked before anything is answered, fetched or played,
`player.switch_podcasts` ends what plays: one row for the house, following and played for each profile, `u.podcast*`; an address comes in by `look` only and is in no log; from outside nothing
makes the server fetch) over `server/podcastfeed.py` (the feed as plain words, a DTD refused), `tests/test_podcasts.py`, `tests/test_podcastfeed.py`,
`server/podcasttitles.py` (`short_title`: an episode's title without what nearly all of its podcast's begin with; the page shows it through `shownTitle(t)`, the publisher's own `title` stays), `tests/test_podcasttitles.py`,
`server/podcastrelay.py` (an episode, `/media/<n>` and `/api/files/<n>` from `podcasts.NUMBERS` up, passed on from its publisher while it plays: nothing kept, no ffmpeg ever, a pause gives the
place back, two files never in one answer), `tests/test_podcastrelay.py`; an episode in the player: `Player.play_episode`, `player._track` (the one place that knows both kinds: `database.get_track` knows no
episode, so nothing that reads files gets one; an episode can stand among music in a queue (`podcasts.to_queue`, `Player._ask_first`: its publisher is asked when its turn comes, with no lock held; a queue of music alone takes the way it always took) and in a playlist (`podcasts.lines`, `as_line`: `can_play`, `why`; `u.playlist_tracks.track_path` is then `episode:` and a hash), `tests/test_mixed_queue.py`, `tests/test_playlist_episodes.py`), the place in `_follow_episode` and `_keep_spot`, rules in `shared/cases/podcasts.json`, `tests/test_podcast_play.py`,
`server/podcastpictures.py` (their pictures: fetched once by the server, kept in a cover's sizes, `/art/<hash>`; the address stands in library.db only as a hash), `tests/test_podcast_pictures.py`,
`server/episodewave.py` (an episode's waveform: once it has played for 30 seconds at home, its whole file is fetched a second time, `outward.SOUND`, one at a time, read by ffmpeg as a stranger's file and deleted;
only the outline stays, `podcast_outlines` in library.db under `podcasts.outline_key`; asking for one starts nothing; `track.waveform` says when it is there; an MP3 or AAC is read while it comes: `_Meanwhile`, `track.waveform_part`, `?part=1`, and the page lets it grow, behind what is here and without a stop: `static/js/wave-front.js`, rules of every client: `shared/cases/wave-front.json`)
and `server/episodelevels.py` (the levels for its VU meters, from the same file by a second ffmpeg; `data/episode-meters/`, 50 MB at most, in no backup; `track.meters`, and `track.meters_coming` while they
are to come; what the page does meanwhile: `NpLayout.episode`), `tests/test_episodewave.py`,
`server/episodeahead.py` (both for a new episode before anybody plays it: only when a follower listened to the podcast in the last 40 days (`podcasts.LISTENED`, `u.podcast_heard`: a day, in no answer), while nothing plays;
each one begun is written down first, `podcast_ahead`, and that is what the limits count), `tests/test_episodeahead.py`,
`server/episodeformat.py` (what an episode's file is, MP3 128 kbit/s, from bytes that are here anyway: `podcasts.saw_file` keeps it with the episode; the publisher is never asked for it), `tests/test_episodeformat.py`,
`static/js/asleep.js` (music is started for a device that sleeps: asked first, nothing is sent before the answer; what starts music goes through `Asleep.asks`; rules of every
client: `shared/cases/asleep.json`),
`server/otherserver.py` (music that another wax-player of the house plays on the same device: found by the address the device gives (`follow`), shown by
`Player.state` as our own (a track we have too under our number, else one from `FOREIGN` up), the buttons passed on to its server (`tell`), nothing counted here;
inside the player it stays `external`, with `Player.other`; its answers are read field by field, only from the home network), `tests/test_otherserver.py`,
`server/seektime.py` (the byte of a time in FLAC/MP3/WAV/AIFF, files only read; DLNA time seek answers; and the Evo's own seek byte,
lost in long silences, corrected on the next open-ended GET range request after a seek wax-player sent: `hint`/`take_hint`/`drop_hint`, `Handler._corrected_start`;
`DEBUG_MEDIA=1` logs renderer requests), `Player.seek` holds the target (`SEEK_HOLD`, `SeekHold`: in the track it was made in, moved on only while the device plays) until the device reports it; `Player.jump_by` (`/api/player/jump`: so many seconds from where the device is now, quick presses add up; `shared/cases/jump.json`),
`server/scanner.py` (new music between scans: `watch_step` looks at folder dates every `check_minutes()`, `_settle` reads a
file once its copy is done (`FILE_QUIET`), `_arriving` folders until `FOLDER_QUIET`, `arriving_album_ids()` skipped by album
info, loudness, duplicates and the trash; `tests/test_new_music.py`), `server/scanner.py` `_disc_folder_titles` (disc subfolders CD1/, Disc 2/ are one album when their titles agree but for a disc
marking or punctuation; an untitled disc joins; discs with titles of their own, like a box of albums, stay apart),
`server/albumsets.py` + `static/js/albumsets.js` (albums the owner groups into one multi-disc album: `u.album_sets`, `u.album_set_discs` by album key.
A layer over `rebuild_albums` (`_lay_sets`): `tracks.home_key` is the album key without the sets, the albums inside leave `albums` for `set_discs`
with their id and cover, and nothing of theirs is rewritten: plays, listens and loudness stay under the disc's key, so read them through
`set_discs` (or `database.HOME_KEY`) and levelling works by that key, per disc. A set can be one disc ("merged", also one album of several discs): `u.album_set_tracks` numbers its tracks by path, `tracks.set_no` shows it
(read a number through `database.TRACK_NO`), and it is one album for levelling (`level_key`), History and Stats (`database.ALBUM`). Suggestions (`_clusters`) come from folders, never from equal
titles, which are copies. `Selection` is the Select mode of the wall, started from the shortcuts menu), `tests/test_albumsets.py`,
`static/js/onedisc.js` (a set as one disc: the orders its tracks can have and what a typed number does, rules of every client: `shared/cases/one-disc.json`),
`static/js/discs.js` (an album of 4 discs or more: one disc at a time with a selector that stays at the top, or "All"; which disc is shown first is a rule of every
client, `first` in `shared/cases/album.json`; the drawer's Album tab keeps its one list),
`static/js/lyrics.js` (lyrics on Now Playing, an experiment that only the Kotlin server has: `LyricLines` are the sums, `Lyrics` the lines; where they stand is `nowplaying.js` `_placeLyrics`; the words are never written as HTML; `tests/lyrics.test.js`, `tests/screenshots/lyrics.spec.js`, invented words only),
`static/js/sound-levels.js` (`SoundLevels`: the levels of the track that plays, one answer for the VU meters and for `PlayingIcon`, the speaker of the playing line, whose waves follow
the music; it asks for them only while its line is seen and the music has played for three seconds; its sums are rules of every client, `shared/cases/playing-icon.json`, `tests/sound-levels.test.js`),
an album's lines (`_tracklistHtml`, `.track-row`): all as high as two lines of title, the gaps between what is seen, three buttons with a mouse, for a finger one with a menu that has the whole title at its top (`Playlists.lineButtons`),
`static/js/longtitles.js` (`Marquee`: a cut title marked
`data-slide` slides under the mouse, one at a time, and on a touch screen only the one that plays, once a track; write a title that polls draw again with `Marquee.text`),
`static/js/shortcuts.js` (the ... menu of the top bar and of Now Playing: what the page shows can do first, then what is wanted anywhere;
a new item is a second way to something that has its own place) over `popmenu.js` (the app's one popup menu, the covers' play button too),
`static/js/keys.js` (cards and rows with the keyboard: the title is the button, `rowKey()`, Enter is the click of its row; a list says `data-rows`
(`grid` for the wall), one Tab stop with arrows inside, and is drawn again through `Keys.keep` so the focus stays; a new list of rows does the same),
`static/js/coverflight.js` (an album opens: its cover grows from the wall into the page, and back; `motionOk()` in helpers.js before any movement),
kept smooth by `_watchWall` in `library.js` (albums far from the screen are skipped),
`server/albumedits.py` + `static/js/albumedit.js` (the owner's corrections of an album: title, artist, year, genres; `u.album_edits` by album key.
Files are never written, and the key comes from the tags only, never from a correction, so nothing the owner liked, tagged or played moves.
`rebuild_albums` groups by the tags, then lays the corrections (`lay`): `albums` and `tracks.edit_*` say what is shown, the tag columns stay as
read. Show a track's names through `database.ARTIST`, `YEAR`, `GENRE` or `get_track`, group by the plain columns. A track by the album's artist
follows its new name, a guest does not. A set keeps its names in `u.album_sets`, only its genres here. The streamer's own screen changes with the
next track it is sent: a next track sent twice may play twice), own cover pictures in `covers.upload` (source `upload`), `tests/test_albumedits.py`,
`server/tracktitles.py` + `static/js/albumtitles.js` (an album's track titles from MusicBrainz, by hand, from Edit album: editions, old and new side by side; `u.track_edits` by track path, laid by
`rebuild_albums` as `tracks.edit_title`; the page names tracks, never a title, the server keeps its answer for it. `tracks.title` stays the file's: show a title through `database.TITLE`,
compare files by the plain column), `tests/test_tracktitles.py` (it counts who reads which),
`server/duplicates.py` (duplicate albums for Settings > Tidy up: an error in one folder, a warning across folders, the copy to keep;
`explain` says what an error is: copies (same track titles) or a split album with tags that disagree, and only copies can be fixed; the discs
of one set (own subfolders or disc tags, other tracks) are not listed: owner decision),
`server/trash.py` (the only code that changes music folders: fixing duplicate copies from the Review list, one or several,
into `.wax-trash/`; no switch (owner decision): LAN only, a writable mount, two confirmations in the page, the typed title or
`REMOVE <n>` checked again on the server, every item checked before anything moves, one removal at a time (`_lock`); emptying the trash is separate),
`server/updates.py` + `static/js/updates.js` (new versions, Settings > Updates, `docs/history/app-update.md`: GitHub's latest release once a
day, `User-Agent: wax-player` only, never offline, `UPDATE_CHECK=0`; the card once a day per browser, closed per version, not for one that
failed or was left; Update and Go back, LAN only, confirmed, ask the launcher (Self-update, below). No Docker socket, ever: owner decision.
`tests/test_updates.py`),
`server/calibrate.py` + `static/js/calibrate.js`: timing calibration of the meters (click track, taps on the server's clock,
the player's poll pauses via `Player.calibrating`, the music comes back after).
Backlog from the owner: settings page to configure the scan folder(s), several folders; persist the play queue across
restarts; Screenshot Tests with fake data only (no real library content in the public repo).
Demo site (GitHub Pages): `demo/` (service worker `sw.js` + `fake-api.js` over `demo-data.js`: the sixty
invented albums of `demo-albums.js`, their covers drawn there; no real name in it, owner decision; no sound, the pretend devices only move a clock; the README's pictures (`docs/pictures/`) by `tools/readme_pictures.js`; the
screenshot tests keep the invented `fake-data.js`), and the Synology guide as a page (`/install/`: `demo/guide.py` makes it from
`docs/install-synology.md`, the one text; its form, `demo/install.js`, writes the project's file from the guide's example), built by `demo/build.py`, published by `pages.yml`; some recordings, with their lists and credits, at `/demo-music/v1/` and `v2/`, which the demo itself does not play
(`demo/demo-music/`: a published file never changes under its address nor goes away, new ones get a folder of their own, `v2` so far, whose list names those of before too with `"in"`, `tests/test_demo_music.py` holds the checksums; in no image); `node --test tests/demo.test.js` tests the fake API.
A new API endpoint or field used by the UI also needs `demo/fake-api.js` (and the screenshot mock).
Design system: wax-design, `static/wax-design/` (plan: `docs/design-system.md`): `tokens.css` (palette, roles, radii,
elevation, fonts as `--wx-` custom properties, colours as RGB channels), `tailwind-preset.js` (Tailwind's names read the
tokens), `theme.js` (`WaxDesign`: themes, apply, tokens for canvas), `themes/<id>.css` (a theme sets roles only). One theme
for each profile (`server/appearance.py`, Settings > Appearance; a new installation begins with Wax, `at_start`, black whatever
the device's own setting is: owner decision, for now); a hint of the cover's colour over it, behind what plays and in the text of
the album's details (`static/js/cover-colors.js`; the colour of each cover: `server/covercolors.py`; every client does the same sums, `shared/cases/cover-colors.json`); the app's own per-theme touches and component tokens are at the
top of `styles.css`. Typography: fonts per theme (`--wx-font-*`, their web fonts `--wx-font-source`: after a change run `tools/vendor_files.py`, which makes `fonts.css`), the
type scale (`--wx-text-*`, Tailwind `text-*`) times `--wx-text-scale` (Settings > Appearance > Text size, per browser). `tests/test_design_tokens.py` forbids raw colours in the app's CSS, HTML and JS: add a token instead.
Written to be shared with More'Wax later (it knows nothing about either app). `particles.js` (`WaxParticles`, our own engine, no library):
`hearts(el)` on a like, `broken(el)` on an unlike (`toggleLike`), `burst` for another effect; canvas and clock only while something moves, `tests/particles.test.js`.
Showcase (the component lab): `static/lab/` (served at /static/lab/, and on GitHub Pages at /design/): tokens, themes side by
side, components, volume swipe; relative paths only, the app's own code on pretend data, nothing sent to a device; a new
component goes in `components.html`, a new theme shows up by itself.
Home Screen app: `static/manifest.webmanifest`, `static/icon.svg`, `static/logo.svg` (the tab's) and `static/icons/`, all made from the one drawing `tools/icon/icon.svg` by `tools/icon_files.py` (`tests/test_icon.py`), the title's letters from `tools/icon/title.svg`, `FullScreen` in helpers.js (no button when opened from the Home Screen; a pull down at the top held in full screen).
Self-update (`docs/self-update.md`): `launcher/launcher.py` is the image's first process, root.
It starts the server as the NAS user, and when asked through a pipe (`server/launch.py`: `ready <port>`, `update X.Y.Z`, `back X.Y.Z`) fetches that
GitHub release, checks `release.json`'s signature with `openssl` and `launcher/release-key*.pub`, rehearses it (`server.py --version`),
switches, and goes back if it does not answer. Code lives in `/code` (root's, never in `/data`, whose owner could swap it), the answers
in `/code/state.json`, read by `server/updates.py`; the launcher never reads `/data`. The image's version changed: the image's code runs. `tools/make_release.py` makes and signs
the files in `release.yml` (secret `RELEASE_SIGNING_KEY`, environment `release`). Each release has a kind (`docs/auto-update.md`): `normal`,
`urgent`, or `manual` for a large change; its signed `release.json` carries the last large change along (`manual_since`). Ask the owner which
kind before a release. Version names (`docs/version-names.md`): people read app-2026.1.1, everything else has `26.1.1` (tag, Docker, `release.json`, `/api/status`:
the launcher takes three numbers of at most three digits). `server/versions.py` says it, the page through `names` of `/api/update`; show a version only that way.
Next number: the third goes up for fixes only, the second with anything new (`YY.1.0` first in a new year, UTC); `make_release.py` refuses any other.
`server/autoupdate.py` installs them at night when the owner turned that on (off at first, LAN only): once a minute `tonight`
looks at the hour, the quiet (`player.anything_plays`, an hour), then GitHub, the signed kind and the day of rest; `tests/test_autoupdate.py`. The page says App (the version) and Base (the image: base-2026.1, named in `versions.BASES`; underneath a count, `runtime`). After a change to `Dockerfile`, `docker-entrypoint.sh` or `launcher.py`: does
the app's code need the new image? Then raise `runtime` in `launcher/runtime.json` and name it in `versions.BASES`; or can it do without, but a running server is worse off? Raise `fix` there and the third number in `BASES` (base-2026.1.1, `docs/version-names.md`); always `python3 tools/make_release.py --runtime-files`.
`tests/test_launcher.py` (a pretend GitHub, pretend apps), `tests/docker-update-smoke.sh` (the real image).
Other clients of the API: `shared/` (`examples/` and `themes.json`, made by `node tools/shared_files.js`: run it after a change to wax-design or
`demo/fake-*.js`; `api.json`, the answers' shapes; `cases/`, tests of the rules every client follows, run by the page's code; `queue.json`, the queue's, by the server's: `tests/test_queue_cases.py`), `server/settingslist.py` +
`settingslist.json` (`/api/settings`: the simple settings as a list: a new setting of the page gets a line there too), `server/hello.py` (`/api/hello`: the API
only gets additions), `server/events.py` (`/api/events`: what plays, sent when it changes),
`server/news.py` (that the library changed, and how far a scan is, in that same state: from memory only, `library_turn`, `scan`, `choices_turn`, `labels_turn`), `tests/test_news.py`,
`server/outbox.py` (`POST /api/outbox`: likes, tags, listens and places in episodes that a client tells later, each line once by its id (`u.outbox_seen`, never thrown away, written with what
the line changes); the last word wins by time; names given up lead to the new ones; a new kind of line goes in `_Batch.line`; `tests/test_outbox.py`, `tests/test_episode_lines.py`).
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
Release notes (`docs/release-notes.md`): `server/releases/<version>.md`, for people, one short line for each change, nothing under it; `server/releasenotes.py`, `static/js/release-notes.js`.
At each release Claude writes that file in the version's PR, from `CHANGES/` since the last one, and the owner validates it there: the tests and
`make_release.py` refuse a version without it. `show` names a setting of `INDEX` or a place, `for` what it is about (`USED`).
The server in Kotlin: `server-kotlin/`, the Python server converted line by line, in no release and no image (`server-kotlin/README.md`, `BUILD.md`; `follows.txt` names the commit
it follows). People get the Python one. A fix is made in both servers, in Python first. A new feature is made in `server-kotlin/` only, with a word in `/api/hello`, a page in
`server-kotlin/shared/` and a line in `server-kotlin/tools/new.txt`. The check **Kotlin** compiles it and runs its tests in Java when it or
`shared/` changes; the program for Linux is built by hand so far. Ruff leaves it out.
Agent install guide: `skills/install-wax-player/SKILL.md`, and `skills/install-on-synology/SKILL.md` (in DSM's pages, in a browser;
`tests/test_install_docs.py` keeps the compose file, the guide and the skills the same), also a Claude Code plugin and marketplace (`.claude-plugin/`):
keep it in step with `docs/install.md` and `docs/configuration.md`. `skills/set-up-wax-player/SKILL.md` is for a server that is installed: it leads to the guides.
The README is short and for people; what is technical goes in a guide of `docs/` (its `README.md` lists them), never back into the README. At each release, bump the version in `plugin.json` and write its
notes. The first release of a repository has none before it: `release.yml` then reads `tools/last-release/`, the signed list of the release that
came before it elsewhere. The compose file, the guide and both skills name the image by its Base (`eboudrant/wax-player:base-2026.1`, which `release.yml`
moves to each release): they change with a new Base only (`tests/test_install_docs.py`).
Run the server locally: `MUSIC_DIR=/Volumes/music python3 server.py` (or the `wax-player` entry in `.claude/launch.json`),
UI at http://localhost:8780. Library data in `data/` (gitignored).
On the owner's Mac port 8780 is taken by the server in use (below), so not with the `launch.json` entry there:
`python3 server.py --port 8790 --music /Volumes/music --data <a new folder>`.

## Related context on this machine
- The server the owner uses here runs a release from `~/wax-player-prod`, with the real `data/` (likes, history), started by launchd as
  `com.waxplayer.server` (log: `~/Library/Logs/wax-player.log`). Never develop there or try things on its data. After a release, when the owner asks:
  `git -C ~/wax-player-prod fetch --tags && git -C ~/wax-player-prod checkout vX.Y.Z`, then `launchctl kickstart -k gui/$(id -u)/com.waxplayer.server`.
  The checkout to work in is `~/wax-player-public`, with a worktree for each change.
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
- **Every pull request has an artifact** (owner rule, 2026-12-25; Renovate's have none): one HTML page in its Artifacts tab on GitHub that shows the change at a
  glance. Pictures before and after when something is visible, else a short table or drawing; all in the one file, pictures too (`data:`).
  Invented data only, as in the demo: no real names, addresses, devices, albums or covers.

  ```bash
  gh api --method PUT -H "X-GitHub-Api-Version: 2026-03-10" "repos/eboudrant/wax-player/pulls/<number>/artifacts/<short-name>" \
    -f type=embedded_html -f commit_oid=<the last commit, full SHA> -F body=@<file.html> --silent
  ```

  It belongs to that one commit: after a push the tab no longer shows it, so send it again, at the latest when the pull request is ready. The same address
  without the name lists what is there.
- CI checks, same names as More'Wax (`.github/workflows/ci.yml`): **Python** (`tools/run_tests.py` on 3.12, 3.13, 3.14, with ffmpeg),
  **Python Lint** (`ruff check` + `ruff format --check`), **Python Security** (`bandit -r server/ -ll --skip B104`),
  **JavaScript** (`node --check`, no `eval`), **HTML** (script references in `static/index.html`),
  **Screenshot Tests** (Playwright in Docker, `Dockerfile.test`; fake data only in `tests/screenshots/fixtures.js`, the
  whole API is mocked), **Kotlin** (`server-kotlin/`: compiled, its tests in Java on four machines, only when it, `shared/` or the check changes; the ruleset does not ask for it yet, so look). After a UI change: `npm run test:screenshots:build && npm run test:screenshots:update`, look at
  the new PNGs, commit them.
  A failed Python or screenshot run leaves a page in the PR's Artifacts tab ("Python 3.x failures", "Screenshot diffs": expected,
  actual and diff pictures), made by `tools/check_report.py` and taken away when the check passes again (same-repo PRs only).
  Kept quick: `tools/run_tests.py` runs the test files several at a time (a class with `apart = True` is dealt out), the page tests run on eight
  machines, `.github/actions/needed` skips a check with nothing to do (main after a merge with the same files, page tests when no page file
  changed; a new file the page tests depend on goes in its `paths`), `tests/docker-smoke-all.sh` runs the image's tests at once.
  **A PR's checks end in under 15 minutes** (owner rule, 2026-12-23): each job of `ci.yml` has a time limit (`tests/test_workflows.py`); what takes longer
  is split.
  While the code is being written, only the quick tests of the parts that change (`python tools/run_tests.py <words>`).
  The "PR checks" ruleset on `main` requires all of GitHub's: look at every check before a merge. `docker.yml` publishes the Docker Hub image after a merge.
  Before each push still all of Python: `ruff format . && ruff check . && python tools/run_tests.py`.
- Dependencies: Renovate (`renovate.json`) opens PRs on Monday mornings for the actions, the tools of the checks, Playwright and the icons,
  a week after a version is out. The owner merges them; they have no change note and no artifact. A new Python for the image waits
  for a tick on the "Dependency Dashboard" issue: it changes the Base (`launcher/runtime.json`). A pull request that changes how a page
  looks needs its pictures made again on its branch.
- Lint: `ruff check .` (config in `pyproject.toml`, line length 160). Tests: `python tools/run_tests.py [words of a name]` (or `python -m unittest discover -s tests`, one after another; pytest also runs them).
- Commit trailers used so far: `Co-Authored-By: Claude ...`.
- The name: people read **Wax Player** (page, messages, README, guides); programs keep `wax-player` (repository, image, folders, commands, `"app"`, `User-Agent`).
- Owner preference: do not use em dashes in drafted text (docs, commit messages, UI copy).
