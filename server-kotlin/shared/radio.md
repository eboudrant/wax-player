# `radio`: stations of one's own, live

Only in the Kotlin server, an experiment: `/api/hello` says `radio` while an admin has it turned on. The server knows no station by itself; people add them by the address of the stream. Nothing of a station is kept or recorded.

| | |
|---|---|
| `GET`, `POST /api/settings/radio` | `{"on": false, "off": ""}`; `{"on": true}`. An admin's. `off`: why it cannot be turned on |
| `GET /api/status` | `radio`: whether it is on here |
| `GET /api/radio` | `{"stations": [{"id": 3, "name": "Radio Example", "codec": "aac", "kbps": 192, "art_hash": "", "away": true}]}`, by name. An admin at home gets `address` too. 404: radio is off |
| `POST /api/player/play` | `{"station": 3}`. 404: there is no such station, or radio is off |
| `POST /api/radio/look` | `{"link": "https://radio.example/live.aac"}`: asks the station, up to 15 seconds. `{"found", "name", "codec", "kbps", "away", "known"}`. Ten a minute |
| `POST /api/radio/add` | `{"found": ..., "name": "Radio Example"}`: what was found, within 15 minutes. The list, and the `id` of the new one |
| `POST /api/radio/<id>/edit` | `{"name": ...}`, with `"found"` another address too, with `"image": false` without its image. The list |
| `POST /api/radio/<id>/image` | the picture as the body, JPEG, PNG or WebP, 15 MB at most. The list |
| `POST /api/radio/<id>/remove` | The list |

- At home only, and an admin's where there is a PIN. What goes wrong has a sentence in `error`.
- MP3 and AAC. A playlist file (`.m3u`, `.pls`) leads to the stream in it; HLS does not play.
- `away`: it can be played away from home too. Not one with `?` in its address, as a key is often behind it.
- Played live, and only while somebody listens. Two stations at once in the house, each in up to 8 rooms. A line that breaks is called again for 5 minutes.
- While one plays `external` is true, and `now` has its name as `title`, the song, when the station says one, as `artist`, and `source` "Radio": so a client that knows no radio shows it as another source of the device. `station` stands beside it: `{"id", "name", "codec", "kbps", "art_hash", "song"}`. There is no position, no length, no next and no previous.
- `pause` is `stop`. The queue waits as it was, and `resume` goes on with it.
