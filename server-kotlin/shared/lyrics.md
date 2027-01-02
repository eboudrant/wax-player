# `lyrics`: the words beside the music

Only in the Kotlin server. An experiment: `/api/hello` says `lyrics` only while an admin has turned it on, and without that word none of it is there.

Wax Player shows lyrics that are already beside your music: `Song.lrc` (synchronized) or `Song.txt` (plain text), with the same name as the track. It does not look for lyrics or
download them, and never writes such a file. Use files that you have the right to use.

| | |
|---|---|
| `GET`, `POST /api/settings/lyrics` | `{"on": false}`; `POST {"on": true}` turns it on, and a scan begins. Then `{"on": true, "synced": 8200, "plain": 300, "tracks": 12000}`. An admin's |
| `lyrics` of a track | `synced` or `plain`, by the name of the file; missing: none. In `/api/albums/<id>`, in `/api/catalog`, and of the `track` in `/api/player` and `/api/events` |
| `GET /api/tracks/<id>/lyrics` | `{"kind": "synced", "lines": [{"at": 12.5, "text": "..."}]}`, or `{"kind": "plain", "lines": [{"text": "..."}]}`. 404: none, or no longer there |

- Go by the `kind` of the answer: a file can call itself synchronized and have no time.
- `at`: seconds from the beginning of the track, in their order, each only once. An offset in the file is counted in already. An empty `text` is a pause.
- A `text` can have line breaks: lines with the same time, such as a line and its translation, 8 at most.
- It is a stranger's text: show it as text, never as HTML. At most 5,000 lines, 500 letters in a line and 256 K letters in all; the rest is left out, and
  so is a file over 512 KB.
- The answer comes from the file as it is now, and nothing on the way keeps it. A client that keeps an album keeps its lyrics as long as the album.
- Which line is sung: the last one whose `at` is not after the position. The cases are in `cases/lyrics.json`, and how a file is read as well.
- Not for guests of a jam, and not for episodes.
