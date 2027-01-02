# `decades`: a playlist for each decade, that follows the library by itself

Only in the Kotlin server; `/api/hello` says `decades`. Each profile has its own. Nothing has to be made first: playing one makes it.

| | |
|---|---|
| `GET /api/decades` | `{"decades": [{"decade": 1990, "name": "1990s", "playlist": "decade-1990-main", "made": false, "tracks": 1204, "duration": 289000.0}, ...]}`, the oldest first |
| `POST /api/player/play` | `{"playlist": "decade-1990-main", "shuffle": true}`: plays it as any playlist, and it is made if it was not. Twice at the same moment makes one |
| `GET /api/playlists/<playlist>` | as any playlist, also before it is made. Its lines go by year, artist, album, disc and track, and each says `year`. At most the first 5,000: `tracks` and `duration` are of all, and playing it takes all |

- Each decade with 10 tracks at least, or whose playlist was made, also with fewer and with none. All before 1950 is one: `decade` 0, `name` "Before 1950". By the year that the albums show; an album without one is in none.
- Once made it stands in `GET /api/playlists` too, with `decade`; not in `?track=`, as nothing can be added to it. `rev` is another number when its music changed.
- `add`, `remove`, `put_back` and `move` are refused: 409, with the reason in `error`. `rename`, `delete`, `restore` and `purge` are as for any playlist. Played after it was deleted, it is a new one. Played incognito, it is not made.
- A client without `decades` shows the made ones as playlists. An id that begins with `decade-` is the server's: a new playlist with one is refused.
- What is offered: `cases/decades.json`.
