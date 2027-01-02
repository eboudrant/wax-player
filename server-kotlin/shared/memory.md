# `GET /api/log/memory`: how much memory the server uses

Only in the Kotlin server, and only on Linux: elsewhere, and in the Python server, the answer is 404. For an admin, at home. Ask when somebody opens the chart, never by the clock.

`?range=` is `day` (when it is missing), `week`, `month` (30 days) or `quarter` (92 days). Another one: 400.

| | |
|---|---|
| `from`, `now` | the range, in seconds since 1970 |
| `every` | the seconds that one point stands for |
| `points` | `[at, lowest, mean, highest]`, in bytes, the oldest first, 300 at most. In `day` the three are the same, unless two numbers fall into one stretch, as after a start. Where nothing was noted there is no point: after more than two and a half times `every`, leave a gap |
| `lowest`, `mean`, `highest` | of the whole range; `null` without a point. The mean counts every number, so take it from here and not from `points` |
| `starts` | `{"at", "clean", "updated"}` for each start of the server in the range. `updated`: the version, as it is said, when another one ran before; else `null`. `clean`: `false` when the run before did not end by itself (it was killed, or the power went), `null` when nobody knows |
| `bytes` | how much it is now |
| `high` | from here on it is worth a look |
| `since` | the first point that there is, `null`: none yet |

- `GET /api/log` has `memory`, the number of now: where it is missing there is no chart to offer.
- The number is what the process has for itself, in memory or put out to the disk. Files that the system keeps in memory are not counted, so a container's own number is often higher.
- To see whether it grows, compare the lowest values of calm nights. The mean moves with use.
- It is read every five minutes: a peak between two readings, such as a backup or a large answer, is not seen. `highest` is the highest of the readings, no proof that the limit was never near.
