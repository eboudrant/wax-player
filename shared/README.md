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

**Changing the API**: fields are added, never renamed or removed, because a client can be older than the server. When something new
matters to a client, the server also names it in `can` (`GET /api/hello`).
