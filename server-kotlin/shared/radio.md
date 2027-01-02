# `radio`: stations of one's own, live

Only in the Kotlin server, an experiment: `/api/hello` says `radio` while an admin has it turned on. The server knows no station by itself; people add them by the address of the stream. Nothing of a station is kept or recorded.

| | |
|---|---|
| `GET`, `POST /api/settings/radio` | `{"on": false, "off": ""}`; `{"on": true}`. An admin's. `off`: why it cannot be turned on |
| `GET /api/radio` | `{"stations": [{"id": 3, "name": "Radio Example", "codec": "aac", "kbps": 192, "away": true}]}`, by name. An admin at home gets `address` too. 404: radio is off |
| `POST /api/radio/look` | `{"link": "https://radio.example/live.aac"}`: asks the station, up to 15 seconds. `{"found", "name", "codec", "kbps", "away", "known"}`. Ten a minute |
| `POST /api/radio/add` | `{"found": ..., "name": "Radio Example"}`: what was found, within 15 minutes. The list |
| `POST /api/radio/<id>/rename`, `/remove` | `{"name": ...}`. The list |

- At home only, and an admin's where there is a PIN. What goes wrong has a sentence in `error`.
- MP3 and AAC. A playlist file (`.m3u`, `.pls`) leads to the stream in it; HLS does not play.
- `away`: it can be played away from home too. Not one with `?` in its address, as a key is often behind it.
- Playing one is not there yet.
