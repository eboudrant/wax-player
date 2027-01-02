# `order`: the tabs and the tags in an order of one's own

Only in the Kotlin server; `/api/hello` says `order`. Each profile has its own. The tags stay everybody's, only their order is one's own.

| | |
|---|---|
| `GET /api/order` | `{"tabs": ["albums", "playlists", ...], "tags": ["late night", ...], "changed": ["tags"]}`: both lists whole, as they are to be shown. `changed`: which have an order of their own |
| `POST /api/order` | `{"tags": ["rain", "late night"]}`, `{"tabs": [...]}` or both; then the answer of `GET`. An empty list: the usual order again. 200 names at most, each once: send the first 200, the others follow in their usual order. At home only |

- `tabs`: `albums`, `playlists`, `podcasts`, `radio`, `artists`, `genres`, `labels`, `tags`, `folders`, `tracks`. A client leaves out those that it does not have, or that are not there now.
- What came since is in the lists already: a new tag at the end, a new tab after the one that stands before it in the usual order.
- `choices_turn` in `/api/player` and `/api/events` is another number once the profile's order changed.
- A client without the server follows `cases/order.json` with what it knows.
