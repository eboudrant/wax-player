# `episode_news`: told of a new episode while it is not open

Only in the Kotlin server, and **asleep**: no relay is written in the program, so `/api/hello` never says `episode_news`, the requests below answer 404 and nothing is sent.
This page says how it will work.

When a podcast that a profile follows has a new episode, the server seals a message for each client that asked for it and gives it to a relay, which passes it on. The relay
cannot read it: only the client has the key. The client's own address never comes to the relay.

## What a client says: `POST /api/podcasts/tell`

```json
{"to": "<where it can be told>", "was": "<that, before it changed, or none>", "way": "a", "device": "<its number, with an invitation>", "podcasts": [{"id": 12, "after": 100000000345}]}
```

- Always all of it, for the profile of the request. A second time changes nothing, no podcast ends it. The answer: `{"ok": true, "podcasts": [12]}`, those that the profile follows.
- `to`: 1 to 400 of `A-Za-z0-9:_-`. `way`: 1 to 20 of `a-z0-9-`, which the server passes on and does not know.
- `after`: the newest episode that the client knows there.
- `device`, for one that came in with an invitation; the key is then HMAC-SHA256 with `shared` (see `prove` in `shared/cases/invitation.json`) as its key, of three lines:
  `wax-player tell 1`, the server's lasting name, `to`. Else `key`: 32 bytes as base64 for addresses, at home only.
- From outside a device speaks for itself alone.
- 409: too many (20 devices of a profile, 100 of a server, 50 podcasts of a device).
- It ends with its podcasts, its profile, its device, the switch, 180 days without a word, or 45 days without one at home when it has a `key` of its own.

`GET /api/podcasts/tell` says how many devices of this profile are told, `{"devices": 1}`, and `POST /api/podcasts/tell/end` ends them all. Both at home only.
`/api/settings/podcasts` has the admin's switch, `news`.

## The message

`{"v":1,"server":"...","at":1767200000,"count":5,"news":[{"podcast":12,"episode":100000000347,"title":"..."}]}`: the newest three at most, `count` is all that is new since the client
was last open. Filled up with spaces to 1024 bytes, then ChaCha20-Poly1305 (RFC 8439) bound to `wax-player tell 1`. As it is sent: the byte 1, the 12 bytes of the nonce, the sealed
text with its 16 bytes, as base64 for addresses without `=`, always 1404 letters. What opens and what does not, and what is shown: `cases/episode-news.json`.

## What a relay gets: `POST https://<relay>/1/tell`

`{"way": "a", "to": "...", "sealed": "..."}`. Only the status counts: 200 it is on its way, 410 nobody is there any more, 400 not understood. Everything else: again after 1, 5, 15, 60 and
120 minutes, then every 4 hours, for a day. One message for each client after a round of feeds, one a second at most.
