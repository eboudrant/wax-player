# shared: what the web page and other clients of the API have in common

Plain JSON files, no code.

| File | What it is | Made by |
|---|---|---|
| `examples/` | answers of the API, with invented music | `node tools/shared_files.js` |
| `api.json` | the shape of those answers | by hand |
| `cases/` | what goes in and what must come out, for a rule that every client follows | by hand; `cover-colors.json`: `node tools/shared_files.js` |
| `themes.json` | every wax-design theme, its colours worked out | `node tools/shared_files.js` |

`node --test tests/shared.test.js` says when a made file is out of date, and runs the cases on the page's own code; `queue.json`, the queue's rules, is run on
the server's player by `tests/test_queue_cases.py`.

**`api.json`**: `types` lists the fields that must be there. `"number?"` may be null, `"any"` is a value of any kind, `["Track"]` is a list, a name with a capital is another
type. An answer may hold more than is listed: a client ignores what it does not know. The real server (`tests/test_shared.py`) and the demo's
fake API (`tests/shared.test.js`) are tested against it.

**What a client tells later** (`POST /api/outbox`, `"outbox"` in `can`): likes, tags and listens from while the server could not be reached, each with an id of the
client's, each counted once. The lines and the answers are described at the top of `server/outbox.py`; `OutboxAnswer` is the answer's shape. A refused line also
has `why`, and a line about something that has moved has `now_at`, its new name.

**Playlists** (`/api/playlists`, described at the top of `server/playlists.py`): each profile's own. A change says what is done, not how the playlist looks afterwards;
`cases/playlists.json` has what each one makes of it, for a client that shows it before the answer is there. The name in `can` comes when all of it is there.
Outside a request has 64 KB at most, so many tracks go in parts of 4,000, each `add` with its own `once`. 503 is "too much at once": wait, then send the same again; playing a playlist says it with 409.
A playlist of more than 20,000 tracks is refused for a queue there (409).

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
**At home in one step** (`"joins_home"` in `can`): a device takes the invitation at home and is in at once. `POST http://<address at home>/api/outside/join`
`{"invitation", "key", "device", "covered", "check"}` answers `{"server", "profile", "device", "away", "proof"}`. With `away` it is in from outside too, by the name in the code; else at home only.
Neither the secret nor the key is sent, and the answer counts only with its right `proof`: `join` in `cases/invitation.json` has each value. A server without that word, or a device that is not at
home: `/auth/join`, as above. A code for home only is `wax-player://invite/2/-/<secret>/<address at home>/<lasting name>` (`home_only` in the cases), which a device from before calls too new.
A device for home only never sends its key anywhere, and takes a name for outside only out of a code, never from an answer. To listen from outside later it needs a new invitation; `before` and `before_proof`
then give up its old place in the list.
**Is this device still in?** The same `/api/outside/prove` with `"gone": true` tells one that was removed so, with a proof of its own (`still_in` in the cases). `no_device`, this server does not know it, has no proof:
anybody on the network could say that, so a device may tell the person, but takes nothing away for it. With `used`, its own proof, a use at home
counts as one: the list shows it, and the 90 days after which a key that is not used ends outside begin anew, unless they are over already.
**What a client does without a proof**, the same whether there was none, no answer or a wrong one: with the right lasting name on this network it goes home, shows the library and
plays, as nothing secret goes out for that. The admins' PIN, and what it gave, go out only after a proof on this network, or after the person said "I am at home" there. That yes
ends with the next change of network, start or wake. It is asked when something needs the PIN, not at each coming home. A client that has the https name may also stay there.
The proof keeps out who has another address and only passes the question on. It does not tell whether somebody took over the server's own address, or reads along: that port speaks plain http.

**Changing the API**: fields are added, never renamed or removed, because a client can be older than the server. When something new
matters to a client, the server also names it in `can` (`GET /api/hello`).
