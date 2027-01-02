# `hidden_labels`: a record label that is left out of the list

Only in the Kotlin server; `/api/hello` says `hidden_labels`. The same for everybody at home, as tags are. The albums stay in the library, and nothing else of them changes.

| | |
|---|---|
| `GET /api/labels` | without those that are hidden |
| `GET /api/labels/hidden` | `[{"id": "harbour tapes", "name": "Harbour Tapes", "count": 3, "albums": [4, 9, 31]}]`, by name. `albums`: as in `/api/labels`, empty when there are none now |
| `POST /api/labels/hidden` | `{"id": "harbour tapes", "hidden": true}`, or `false`: shown again. Then the answer of `GET /api/labels/hidden`. 404: no such label. At home only, and an admin's once there is a PIN |

- A hidden label stays hidden when new albums of it come, after a scan and in a backup.
- An album of a hidden label is not one without a label: leave it out of "Label not known".
- `labels` of an album still names it. Its `id` is not in `/api/labels`: then the name leads nowhere.
- `labels_turn` in `/api/player` and `/api/events` is another number after a change.
