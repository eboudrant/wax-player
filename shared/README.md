# shared: what the web page and other clients of the API have in common

Plain JSON files, no code.

| File | What it is | Made by |
|---|---|---|
| `examples/` | answers of the API, with invented music | `node tools/shared_files.js` |
| `api.json` | the shape of those answers | by hand |
| `cases/` | what goes in and what must come out, for a rule that every client follows | by hand; `cover-colors.json`: `node tools/shared_files.js` |
| `themes.json` | every wax-design theme, its colours worked out | `node tools/shared_files.js` |

`node --test tests/shared.test.js` says when a made file is out of date, and runs the cases on the page's own code; `queue.json`, the queue's rules, is run on
the server's player by `tests/test_queue_cases.py`. The server in Kotlin runs the same cases as the Python one in its own tests; the answers that only it gives are described in
[`server-kotlin/shared/`](../server-kotlin/shared).

**`api.json`**: `types` lists the fields that must be there. `"number?"` may be null, `"any"` is a value of any kind, `["Track"]` is a list, a name with a capital is another
type. `sometimes` has fields that may be missing. An answer may hold more than is listed: a client ignores what it does not know. The real server
(`tests/test_shared.py`) and the demo's fake API (`tests/shared.test.js`) are tested against it.

**What a client tells later** (`POST /api/outbox`, `"outbox"` in `can`): likes, tags and listens from while the server could not be reached, each with an id of the
client's, each counted once. The lines and the answers are described at the top of `server/outbox.py`; `OutboxAnswer` is the answer's shape. A refused line also
has `why`, and a line about something that has moved has `now_at`, its new name.

How far somebody got in an episode is told the same way (the line `episode`) to a server with `"episode_lines"` in `can`. It is there with `"podcasts"`, so not while podcasts are
switched off: the client keeps the line until it is, also when it was refused as `off`. A line refused as `episode` can go.

**Playlists** (`/api/playlists`, described at the top of `server/playlists.py`): each profile's own. A change says what is done, not how the playlist looks afterwards;
`cases/playlists.json` has what each one makes of it, for a client that shows it before the answer is there. The name in `can` comes when all of it is there.
Outside a request has 64 KB at most, so many tracks go in parts of 4,000, each `add` with its own `once`. 503 is "too much at once": wait, then send the same again; playing a playlist says it with 409.
A playlist of more than 20,000 tracks is refused for a queue there (409).

**The profiles** (`profiles` in `/api/status` and `/api/profiles`): who a request without a profile is about is `main`, by its id. `place` is for the screen only: show them by it, from 1, and
behind them, as they come in the list, those with 0. Never take the first of a list for `main`. A server from before has no `place`.

**The admins' PIN** (`"admin"` in `/api/status` and `/api/profiles`): `four_digits`, at home only, is true when the server knows that the PIN has exactly 4 digits, so a
client can draw a box for each and send the last one by itself. False is everything else: longer, not known yet, no PIN. A server from before has no such field; then, as with
false, ask with a field and a button. A new PIN of four same digits or a row is refused (400): `cases/admin-pin.json`.

**A device that sleeps** is not woken unasked: a client asks first where to play, "Wake up" or here. When it asks, what "here" plays, and that nothing is sent before
the answer: `cases/asleep.json`. No server field is new: `standby` in `/api/player`, `power` in `/api/renderers`.

**A client that plays is a device for itself only.** Nobody else is shown it, can choose it or plays on it, also with one queue for every device; who plays on it has a
queue of their own there. A client goes by the `zone` of the answers, as before: `cases/own-device.json`.

**The library changed** (`"library_news"` in `can`): `library_turn` in `/api/player` and `/api/events` is another number when the albums, their covers or their tags changed, when music began or ended to arrive, and
after a start of the server: read the library again then, and never ask on a timer. `scan` is `{"phase", "done", "total"}` while a scan goes on, else null. While much happens both change every
five seconds at most, and the last change is never left out. `choices_turn` is another number when something changed that `/api/status` says of this profile or of the server: its theme, its meters'
look, its cover colours, the profiles, that there is a PIN, or that podcasts are on: ask `/api/status` once then.
`labels_turn` (a server of before has none) is another number when record labels were found, or the search for them began: once a minute at most while it goes on, and always at its end.
Ask `/api/status` for `labels`, and `/api/labels` if it is shown, then; the albums need not be read again.
A client that shows no labels leaves this number alone. They come with or without a device. Not in the answers to a command: there a missing one means nothing.

**A jump** (`"jump"` in `can`): `POST /api/player/jump` `{"seconds": 30}` or `-30`, 600 at most each way, counted by the server from where the device is at that moment, not from what
a client last saw. Several quick presses add up. Where one leads, for a client that shows it at once or plays by itself: `cases/jump.json`. 409: nothing plays.

**An episode of a podcast** plays with `POST /api/player/play` `{"episode": <its number>}`, from where this profile stopped, or `{"from_start": true}` with it. It is alone in the
queue, the music stops after it, and repeat does not apply. In `/api/player` and the queue it has the shape of a track, with `"kind": "episode"`, `"podcast"` and `album_id` 0: no
playlist. `short_title`, also in the podcast's list, is what to show: without what nearly all titles of a podcast begin with, often its name (so show that
beside it, but not on its own page). `title` is the publisher's own, for its details and for searching. `"waveform"` in `/api/player` is true once
`/api/tracks/<number>/waveform` has one: some minutes after an episode was first played at home, so it can come while it plays. Asked before that, it answers 404 and starts
nothing. `"waveform_part"` is more than 0 while it is being made and a part of it is there, and another number, 40 of them at most, each time there is more:
`/api/tracks/<number>/waveform?part=1` then answers `{"until": 1200.5, "points": [...]}`, the points of the seconds up to `until`, evenly, 1000 at most, on nearly the scale of the whole. Ask
when the number changes, never on a timer: `/api/events` tells of it. Only for the profile that plays it, at home and not in private listening. Do not keep a part. 0 with `"waveform"` false:
there is none, or the part was dropped again. The same with `"meters"` and `/api/tracks/<number>/meters`, which come a little later from the same file. `"meters_coming"` is true while they are being made or are to
be, as long as it plays: a place for them can be kept free. Both false, or missing: there will be none, for whatever reason. None for an episode of more than six hours. From
outside `"meters_coming"` is always false. The server keeps the place, not in private listening. Where Play begins and when one counts as played, for a client that plays by itself:
`cases/podcasts.json`. 404: not one of this profile's.
How it is drawn while it grows, smoothly: `cases/wave-front.json`. Fifteen pictures a second are enough while it waits for pieces, which takes minutes, and thirty for the end.

**An episode can stand in a playlist and in the queue** (`"episodes_in_lists"` in `can`; without it send no episode's number there): its number may be among `track_ids`
wherever tracks are put in. One that this profile does not follow, or that is gone, is left out and counted in `missing`; nothing left: 404. Its line in a playlist has
`"kind": "episode"`, and `can_play`; when that is false, `why` says `"gone"` (its podcast no longer has it) or `"left"` (no longer followed, or podcasts are turned off), its `id` may be
null or not, and it is passed over. It is no track whose file is gone: whoever follows the podcast again has it again. `episodes` of a playlist: how many of its `tracks` are episodes.
In the queue `position` and `played` are there for whoever it plays for only. Each goes on at its listener's place. The title beside the podcast's name: `cases/podcasts.json`, `beside`.

**An episode can be liked** (`"episode_likes"` in `can`): `POST /api/like` `{"kind": "episode", "id": <its number>, "liked": true}`, by who follows its podcast; taking a like back
always works. `liked` is in every answer about an episode and in `/api/player`, and `likes` there tells of it with the kind `episode`; the `n` of `likes` only goes up, also over a start of the server, so the last one seen can be kept. `GET /api/podcasts/liked?start=0`: those of all
podcasts, the last liked first, 50 at a time; a like that changes between two pages moves the rest by one, so pass over a number that is there already, and read again when `likes` tells of a change. Told later: the line `like` with `"kind": "episode"` and the names that the line `episode` has. A like goes with the podcast, 30 days after
this profile stopped following it.

**An episode can have bookmarks** (`"bookmarks"` in `can`), each profile's own. `bookmarks` is their number, with each episode in a list; `marks` are the marks themselves, by place, in
`GET /api/podcasts/episodes/<n>`. `POST /api/podcasts/bookmark` `{"id", "episode", "position"}` makes one, with `color` (`""`, `"yellow"`, `"green"`, `"blue"`, `"pink"`) and `comment` (200
characters at most) if there are any; the client makes the `id`, 32 letters and digits, so one that is sent twice is one mark. `{"id", "color"}` and `{"id", "comment"}` change one, its place stays.
`{"id", "gone": true}` takes one away, always and for good, also before the server knows it: an "Undo" makes a new one with a new id, and says `podcast` and `title` too, for an episode that left its feed. 400: 200 in an episode and 5,000 in all at most, and what is wrong in plain words. `marks_turn` on the
episode that plays, in `/api/player` and `/api/events`, is another number after each change to this profile's marks in it, 0 for none: read the episode again then, and when it is shown. The number says nothing else. To play from one: `POST /api/player/play` `{"episode", "at": <seconds>}`. Told later: the line `bookmark`, with `mark` (its id), the
names that the line `episode` has, `position`, and `color` and `comment` if they are said; or `"gone": true` with `mark` alone. Refused with `why` `"full"` is done with. They go with the podcast, as likes do.

**What an episode's file is**: `codec` (`"mp3"`, `"aac"`, `"flac"`, as a track's), `bitrate` (the average in kbit/s, so "MP3 128 kbit/s"), `sample_rate` and `bits`, in every answer about an
episode, in `/api/player` and in the queue. `""` and 0: not known. The server learns it once somebody has listened to an episode (not in private listening), or when its waveform is made; the
publisher is never asked for it, so many episodes in a list have none. It can change when the publisher sends another file.

**The volume with a finger**: right and up are louder, by the distance and the speed. Up or down gives 5 at most in any 250 ms (with a limit under 50 a tenth of the
limit, one at least), a slanted swipe too, and a quick flick exactly that: `cases/volume-swipe.json` has the rules, the finger's places and the volume at each. What is given on the way is sent, so nothing louder may be in it.

The playing line of a list has a speaker whose three waves follow the music, from `/api/tracks/<id>/meters`: `cases/playing-icon.json` has the rules and numbers. One answer for a track, asked for only while that
line is seen, music plays and the track has played for 3 seconds. Without levels, paused, and where less movement is asked for, it stands still with all its waves.

**Record labels** (`"labels"` in `can`): `GET /api/labels` is the whole list, those with the most albums first: `id`, `name`, `count` and `albums`, the numbers of the albums.
An album's page has its own in `labels`, the first one first. An album can have several, and many have none. "X", "x" and "X Records" are one label, known by its `id`: keep
that, never the name, which is only shown. On a new installation they come in the course of some hours: `labels` in `/api/status` says for how many albums that is done (`running`, `done`, `total`). They are the labels an album came out on first, from MusicBrainz. How the page lists them, in which order and what the
search finds: `cases/labels.json`.

**One disc** (`"one_disc"` in `can`): a set, or one album of several discs, can be one disc. `GET /api/sets/draft?albums=<ids>` then has `merged`, `order_from` ("files",
"tags", "albums" or "hand") and `tracks` in their order; `&alone=1` leaves likely sets out, for one album. `POST /api/sets` and `/api/sets/<id>` take `"merged": true` and `tracks`,
a list of `{"id"}` or `{"ref"}` in the order wanted: they get the numbers 1 to n. Without `merged` a set stays as it is. A set made one disc has `"merged": true` on its page, one
disc without a name, and a `loudness` of its own in place of `disc_loudness`. Which orders there are, and what a typed number does: `cases/one-disc.json`.

**A device outside** (`"invitations"` in `can`): an admin's page shows a square code, and a device that scans it comes in at the port for outside with a key of its own.
`cases/invitation.json` has the texts that are an invitation and those that are not, and what each answer means to a device. The text is
`wax-player://invite/1/<name for outside>/<secret>/<address at home>/<the server's lasting name>`, the last two `-` when the server does not know them. Servers before 26.26.0
make it as `wax-player 1 <the same parts with a space between>`, so a device reads both. A text of more than 1024 characters is none.
`POST https://<name>/auth/join`
`{"secret", "key", "device"}` answers `{"server", "profile": {"id", "name", "color"}, "device"}`: the server's lasting name, who one listens as, and the device's id at this server.
What is sent as `device` is the name it calls itself, for people. `key` is 32 random bytes that the device makes, as base64url without `=`, then sent as `X-Wax-Key` with every request but this one. A device keeps it
unless the answer is 401 with `X-Wax-Why: signed_out`, and never sends it on to another address. `server/invitation.py` says the rest.
At home that name may lead nowhere. Then, before the secret was sent anywhere, a device that knows the server at home by its lasting name takes the invitation there: `POST
http://<address at home>/api/outside/reserve` `{"invitation", "key", "device"}`, the first two as hashes (SHA-256 over the 43 characters, as 64 small hex digits), never themselves.
The answer, `{"ends", "profile"}`, says until when it can come in outside, by the same `/auth/join`; until then its key opens nothing.
**Without a camera** (`"typed_code"` in `can`): the page shows 8 digits beside the square code, for the same invitation, at home only. Once a person has typed them and said yes to
the server they go to, the device makes a secret of its own as well as a key, keeps both, and sends `reserve` with `"code"` added and `invitation` as the hash of that secret. The
answer has `"host"`, the name for outside, and `"server"`, the lasting name, too. Five wrong codes in all end it, the very same request sent again is no new try; `why` says what is not right, and `left` how many tries there are.
The part `typed` of `cases/invitation.json` has all of it.
**Let in by a person** (`"signs_in"` in `can`): a device away from home comes in without an invitation. It makes a proof and a key, 32 random bytes each, and opens
`https://<name>/auth/device?ask=<SHA-256 of the proof's 43 characters, 64 small hex digits>&device=<its name>` in the system's own browser for signing in, never in a page of its own. There
a person of the list signs in and presses. The way back has a code and `from`, the server's name: with another name than the one it began with, the device sends nothing, or
somebody in between would get in. Then `POST /auth/join` `{"code", "proof", "key"}` within two minutes, answered as with an invitation. The device belongs to that person: it
listens as the profile that they have at the time, and is signed out once they are off the list. A stranger outside is not told that
a server can do this; one from before answers that page with 401. `cases/sign-in.json` has every way back and every answer.
**Is this my server?** (`"proves"` in `can`): a device that was in outside asks at home, before it uses what it finds there: `POST /api/outside/prove`
`{"device", "random", "at"}`, and gets `{"proof"}`. `device` is the id that `/auth/join` answered; how the proof is worked out, and what `at` has to be, is under `proof` in
`cases/invitation.json`. It compares in constant time. A device that came in outside once gets the proof also when it was not outside for a long time, and while the port for outside is closed. Behind a container's
own network the server cannot tell, though `can` says `"proves"`: `hello` is proved by nothing, so never go by what is missing there.
**What a client does without a proof**, the same whether there was none, no answer or a wrong one: with the right lasting name on this network it goes home, shows the library and
plays, as nothing secret goes out for that. The admins' PIN, and what it gave, go out only after a proof on this network, or after the person said "I am at home" there. That yes
ends with the next change of network, start or wake. It is asked when something needs the PIN, not at each coming home. A client that has the https name may also stay there.
The proof keeps out who has another address and only passes the question on. It does not tell whether somebody took over the server's own address, or reads along: that port speaks plain http.

**Changing the API**: fields are added, never renamed or removed, because a client can be older than the server. When something new
matters to a client, the server also names it in `can` (`GET /api/hello`).
