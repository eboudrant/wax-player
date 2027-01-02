# `track_format`: what the file is that plays

Only in the Kotlin server; `/api/hello` says `track_format`. Without that word none of it is there, and a client shows nothing of it.

In `/api/player` and in what `/api/events` sends:

| | |
|---|---|
| `track.codec` | as in `/api/catalog`: `flac`, `mp3`, `aac`, `pcm_s16le`, `pcm_s24be` ... `""`: not known, then show nothing |
| `track.sample_rate` | Hz, 0: not known |
| `track.bits` | 0 for what has none (`mp3`, `aac`), or not known |
| `as_it_is` | the device gets the bytes of this file. `false` when nothing plays, and for a browser away from home, which may ask for smaller music |

- It says what the file is, never what the device makes of it.
- Show `codec` as text only, never as a part of an address or of HTML: another server at home can send any word of up to 20 letters, digits and `_`.
- An episode had `codec`, `sample_rate`, `bits` and `bitrate` already; `as_it_is` is new for it too.
- Music that another Wax Player plays on the same device: what that server says of its file. An older one says nothing: `""`, 0, 0. Never what the same song is in this library.
- Another source (`external`, `now`): there is no `track`, and `as_it_is` is `false`.

Sample, the parts that are new:

```json
{"track": {"id": 101, "title": "Harbour Lights", "codec": "flac", "sample_rate": 96000, "bits": 24}, "as_it_is": true}
```
