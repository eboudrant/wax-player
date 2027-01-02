# `bookmarks_all`: all bookmarks of a profile

Only in the Kotlin server. `/api/hello` says `bookmarks_all` while podcasts are turned on; without that word there is no such answer, and a client shows nothing of it.

`GET /api/podcasts/bookmarks?start=0`, at home and outside, for the profile of the request. The last made first, 50 at a time.

| | |
|---|---|
| `total` | how many there are in all |
| `more` | there is a next page: ask again with `start` 50 higher |
| `items` | each a bookmark as in an episode's `marks`, with `added`, seconds since 1970: when it was made. Another color or other words later do not change it |
| `item` | its episode, as in `/api/podcasts/liked` (`EpisodeLiked` in `shared/api.json`) |

- One made on another device between two pages moves the others: leave out an `id` that you have already.
- `item.gone`: the episode left its feed. The bookmark stays, but it may not play.
- A podcast that is no longer followed: its bookmarks are not here. They are back when it is followed again within 30 days.
- To change, remove or make one: `POST /api/podcasts/bookmark`, as before. To play from one: `position` of the bookmark, not of the episode.

Sample:

```json
{
  "total": 1,
  "items": [
    {
      "id": "22222222222222222222222222222222", "episode": 100000001065, "position": 3485.5, "color": "yellow", "comment": "The song from the harbour", "added": 1794830400.0,
      "item": {
        "id": 100000001065, "podcast": 1, "title": "Night Drive 212: Harbour lights", "short_title": "Night Drive 212: Harbour lights", "published": 1794744000, "duration": 9060,
        "position": 0, "played": false, "new": true, "gone": false, "liked": false, "bookmarks": 2, "codec": "mp3", "bitrate": 128, "sample_rate": 44100, "bits": 0,
        "podcast_title": "Night Drive", "art_hash": "fakepodcast00003"
      }
    }
  ],
  "more": false
}
```
