# The server's memory, as a chart

**Intent.** Somebody who runs the server wants to see whether its memory grows, without a terminal. Prompts summary: "could we have a memory chart in the settings for the last interval,
like day, week, month, 3 months, collapsed by default, in the update section".

**Design.** Only the Kotlin server counts, and only on Linux. Every five minutes it notes what the process has for itself, in memory or put out to the disk, without the files that the system keeps
in memory. It keeps a week of these numbers, and the lowest, mean and highest of each hour for three months, in one file of a fixed size. It writes once an hour, so that disks can sleep, and at once
when it is over 200 MB. Each start is marked, and whether the run before had ended by itself. The web app shows one number while the chart is closed, which comes with the log's answer, and asks for
the points only when somebody opens it or chooses another range: 300 at most. For an admin, at home.

**Changes.** `GET /api/log/memory?range=day|week|month|quarter` and `memory` in `GET /api/log` (`server-kotlin/shared/memory.md`). Settings > Updates > Memory.

**Verification.** `test_memory` in Kotlin; a page test on a phone's and a computer's size with six new screenshots. Not yet seen on a server that ran for weeks.

**Files modified.** `server-kotlin/server/.../memory.kt` (new), `start.kt`, `backup.kt`, `handler.kt`, `tools/new.txt`, `shared/memory.md`; `static/js/memorychart.js` (new), `updates.js`, `settings.js`,
`static/index.html`, `static/styles.css`, `static/texts/en.js`; tests.
